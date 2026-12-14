package vowfox.codegen.python

import vowfox.codegen.AuthSchemes
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.ProfiledService

object SecurityPython:

  export AuthSchemes.isJwt

  // sorted so that equivalent OR-alternative sets share one dependency
  def dependencyName(requiresAuth: List[String]): String =
    s"require_${requiresAuth.sorted.mkString("_or_")}"

  def settingLines(ir: ServiceIRFull): List[String] =
    AuthSchemes.credSlots(ir).map:
      case AuthSchemes.CredSlot.JwtSecret        => "jwt_secret: SecretStr | None = None"
      case AuthSchemes.CredSlot.JwtAlgorithm     => "jwt_algorithm: str = \"HS256\""
      case AuthSchemes.CredSlot.Token(n)         => s"auth_token_$n: SecretStr | None = None"
      case AuthSchemes.CredSlot.Key(n)           => s"auth_key_$n: SecretStr | None = None"
      case AuthSchemes.CredSlot.BasicUsername(n) => s"auth_basic_${n}_username: str | None = None"
      case AuthSchemes.CredSlot.BasicPassword(n) =>
        s"auth_basic_${n}_password: SecretStr | None = None"

  def emit(profiled: ProfiledService): String =
    val ir       = profiled.ir
    val schemes  = svcSecurity(ir)
    val needsJwt = AuthSchemes.needsJwt(ir)
    val needsBasic = schemes.exists(s =>
      ssdKind(s) match { case SsBasic() => true; case _ => false }
    )
    val apiKeyClasses = schemes
      .flatMap(s =>
        ssdKind(s) match
          case SsApiKey(location, _) => Some(apiKeyClass(location))
          case _                     => None
      )
      .distinct
      .sorted

    val securityImports =
      (List("HTTPAuthorizationCredentials", "HTTPBearer") ++
        apiKeyClasses ++
        (if needsBasic then List("HTTPBasic", "HTTPBasicCredentials") else Nil)).distinct.sorted

    val combos = AuthSchemes.orCombos(profiled.operations)

    val keyed =
      profiled.operations.filter(o => o.idempotencyKey || o.asyncJob || o.webhook).flatMap(
        _.requiresAuth
      ).toSet
    val schemeSections = schemes.map(s => schemeSection(s, keyed(ssdName(s))))
    val comboSections  = combos.map(comboSection(schemes, _))
    val unauthorizedHelper =
      if schemes.isEmpty then ""
      else
        """|
           |
           |
           |def _unauthorized() -> HTTPException:
           |    return HTTPException(
           |        status_code=401,
           |        detail="Unauthorized",
           |        headers={"WWW-Authenticate": "Bearer"},
           |    )""".stripMargin

    s"""import hmac
       |${if needsJwt then "\nimport jwt" else ""}
       |from fastapi import Depends, HTTPException
       |from fastapi.security import ${securityImports.mkString(", ")}
       |
       |from app.config import settings
       |
       |_bearer = HTTPBearer(auto_error=False)
       |
       |
       |def require_admin(
       |    credentials: HTTPAuthorizationCredentials | None = Depends(_bearer),
       |) -> None:
       |    token = settings.admin_token.get_secret_value() if settings.admin_token else ""
       |    # No token configured (the production default): the surface does not exist.
       |    if not token:
       |        raise HTTPException(status_code=404, detail="Not Found")
       |    supplied = credentials.credentials.encode("utf-8") if credentials else b""
       |    if not hmac.compare_digest(supplied, token.encode("utf-8")):
       |        raise HTTPException(
       |            status_code=401,
       |            detail="Unauthorized",
       |            headers={"WWW-Authenticate": "Bearer"},
       |        )$unauthorizedHelper${schemeSections.mkString}${comboSections.mkString}
       |""".stripMargin

  private def apiKeyClass(location: String): String = location match
    case "query"  => "APIKeyQuery"
    case "cookie" => "APIKeyCookie"
    case _        => "APIKeyHeader"

  private def credentialParam(schemes: List[security_scheme_decl], name: String): String =
    val kind = schemes.find(s => ssdName(s) == name).map(ssdKind)
    kind match
      case Some(SsApiKey(_, _)) => s"$name: str | None = Depends(_${name}_key)"
      case Some(SsBasic()) =>
        s"$name: HTTPBasicCredentials | None = Depends(_${name}_basic)"
      case _ => s"$name: HTTPAuthorizationCredentials | None = Depends(_bearer)"

  private def schemeSection(decl: security_scheme_decl, keyed: Boolean): String =
    val n = ssdName(decl)
    val (singletons, checker) = ssdKind(decl) match
      case kind if isJwt(kind) =>
        (
          "",
          s"""|def _claims_$n(
                |    credentials: HTTPAuthorizationCredentials | None,
                |) -> dict[str, object] | None:
                |    if credentials is None or settings.jwt_secret is None:
                |        return None
                |    try:
                |        return dict(jwt.decode(
                |            credentials.credentials,
                |            settings.jwt_secret.get_secret_value(),
                |            algorithms=[settings.jwt_algorithm],
                |        ))
                |    except jwt.InvalidTokenError:
                |        return None
                |
                |
                |def _check_$n(credentials: HTTPAuthorizationCredentials | None) -> bool:
                |    return _claims_$n(credentials) is not None""".stripMargin
        )
      case SsBearer(_) =>
        (
          "",
          s"""|def _check_$n(credentials: HTTPAuthorizationCredentials | None) -> bool:
              |    expected = settings.auth_token_$n
              |    return (
              |        credentials is not None
              |        and expected is not None
              |        and hmac.compare_digest(credentials.credentials.encode("utf-8"), expected.get_secret_value().encode("utf-8"))
              |    )""".stripMargin
        )
      case SsApiKey(location, paramName) =>
        (
          s"_${n}_key = ${apiKeyClass(location)}(name=\"$paramName\", auto_error=False)\n\n\n",
          s"""|def _check_$n(value: str | None) -> bool:
              |    expected = settings.auth_key_$n
              |    return (
              |        value is not None
              |        and expected is not None
              |        and hmac.compare_digest(value.encode("utf-8"), expected.get_secret_value().encode("utf-8"))
              |    )""".stripMargin
        )
      case SsBasic() =>
        (
          s"_${n}_basic = HTTPBasic(auto_error=False)\n\n\n",
          s"""|def _check_$n(credentials: HTTPBasicCredentials | None) -> bool:
              |    username = settings.auth_basic_${n}_username
              |    password = settings.auth_basic_${n}_password
              |    return (
              |        credentials is not None
              |        and username is not None
              |        and password is not None
              |        and hmac.compare_digest(credentials.username.encode("utf-8"), username.encode("utf-8"))
              |        and hmac.compare_digest(credentials.password.encode("utf-8"), password.get_secret_value().encode("utf-8"))
              |    )""".stripMargin
        )
    val param = credentialParam(List(decl), n)
    val result = if keyed then
      s"""dict[str, object]:
         |    claims = _claims_$n($n)
         |    if claims is None:
         |        raise _unauthorized()
         |    return claims""".stripMargin
    else s"""None:
            |    if not _check_$n($n):
            |        raise _unauthorized()""".stripMargin
    s"""|
        |
        |
        |$singletons$checker
        |
        |
        |def require_$n(
        |    $param,
        |) -> $result""".stripMargin

  private def comboSection(
      schemes: List[security_scheme_decl],
      names: List[String]
  ): String =
    val params = names.map(n => s"    ${credentialParam(schemes, n)},").mkString("\n")
    val checks = names.map(n => s"_check_$n($n)").mkString(" or ")
    s"""|
        |
        |
        |# requires_auth alternatives: a request may satisfy any one scheme
        |def ${dependencyName(names)}(
        |$params
        |) -> None:
        |    if $checks:
        |        return
        |    raise _unauthorized()""".stripMargin
