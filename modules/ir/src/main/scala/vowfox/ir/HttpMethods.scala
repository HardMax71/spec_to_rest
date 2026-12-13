package vowfox.ir

import vowfox.ir.generated.VowfoxGenerated.DELETE
import vowfox.ir.generated.VowfoxGenerated.GET
import vowfox.ir.generated.VowfoxGenerated.PATCH
import vowfox.ir.generated.VowfoxGenerated.POST
import vowfox.ir.generated.VowfoxGenerated.PUT
import vowfox.ir.generated.VowfoxGenerated.http_method

object HttpMethods:

  def lower(m: http_method): String = m match
    case _: GET    => "get"
    case _: POST   => "post"
    case _: PUT    => "put"
    case _: PATCH  => "patch"
    case _: DELETE => "delete"

  def upper(m: http_method): String =
    lower(m).toUpperCase

  def pascal(m: http_method): String =
    lower(m).capitalize
