import sbt._
import java.nio.file.Files
import java.security.MessageDigest
import scala.sys.process.Process

object Distribution {
  private val z3Version = "4.15.4"
  private val mac       = sys.props("os.name").startsWith("Mac")
  private val platforms = Map(
    (false, "amd64") -> (
      "x64-glibc-2.39",
      "a41b690e89c343931471506cdc6d957b6044a200fd2d240cc017432afdff7d3e"
    ),
    (false, "aarch64") -> (
      "arm64-glibc-2.34",
      "9e832578e28d9ed51a79b97948728a874854a3c38ee49e7aae05e7d6e0e93508"
    ),
    (true, "aarch64") -> (
      "arm64-osx-13.7.6",
      "8bb3439772cafd75240d61abf255e89122850bab93563d1283b048359ab4e88f"
    )
  )

  private def fetch(file: File, address: String, checksum: String): Unit = {
    def verified = file.isFile && MessageDigest.getInstance("SHA-256")
      .digest(IO.readBytes(file)).map(b => f"$b%02x").mkString == checksum
    if (!verified) {
      IO.createDirectory(file.getParentFile)
      val request = url(address).openConnection()
      request.setConnectTimeout(20000)
      request.setReadTimeout(60000)
      val source = request.getInputStream
      try Files.copy(source, file.toPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
      finally source.close()
      if (!verified) sys.error("Checksum mismatch for " + address)
    }
  }

  private def solvers(cache: File, input: File): Unit = {
    val (suffix, digest) = platforms.getOrElse(
      (mac, sys.props("os.arch")),
      sys.error("Build on Linux x86-64, Linux ARM64 or Apple Silicon")
    )
    val dist = s"z3-$z3Version-$suffix"
    val zip  = cache / s"$dist.zip"
    val tlc  = cache / "tla2tools-1.7.4.jar"
    fetch(zip, s"https://github.com/Z3Prover/z3/releases/download/z3-$z3Version/$dist.zip", digest)
    fetch(
      tlc,
      "https://github.com/tlaplus/tlaplus/releases/download/v1.7.4/tla2tools.jar",
      "936a262061c914694dfd669a543be24573c45d5aa0ff20a8b96b23d01e050e88"
    )
    IO.copyFile(tlc, input / "tla2tools.jar")
    val z3 = input / "z3"
    IO.unzip(zip, cache, new SimpleFilter(Set(s"$dist/bin/z3", s"$dist/LICENSE.txt")))
    IO.copyFile(cache / dist / "bin" / "z3", z3)
    IO.copyFile(cache / dist / "LICENSE.txt", input / "Z3-LICENSE.txt")
    if (!z3.setExecutable(true, false)) sys.error("Cannot mark Z3 executable")
  }

  private def link(target: File, command: File): Unit = {
    Files.deleteIfExists(target.toPath)
    val relative = target.getParentFile.toPath.relativize(command.toPath)
    if (mac) {
      // The macOS jpackage launcher resolves relative links against the caller's directory.
      // Let the system shell resolve the bundle path before starting the launcher.
      IO.write(
        target,
        s"""#!/bin/zsh -f
                         |exec "$${0:A:h}/$relative" "$$@"
                         |""".stripMargin
      )
      if (!target.setExecutable(true, false)) sys.error("Cannot mark " + target + " executable")
    } else Files.createSymbolicLink(target.toPath, relative)
  }

  def build(target: File, jars: Seq[File], mainJar: File, mainClass: String): File = {
    val cache = target / "verifiers"
    val input = target / "package-input"
    val dest  = target / "runtime"
    val tlc   = target / "tlc.properties"
    IO.delete(input)
    IO.createDirectory(input)
    jars.foreach(jar => IO.copyFile(jar, input / jar.getName))
    solvers(cache, input)
    // TLC extracts standard modules by name. Use each model's private working directory
    // so concurrent checks cannot delete each other's modules while parsing.
    IO.write(
      tlc,
      "main-jar=tla2tools.jar\nmain-class=tlc2.TLC\njava-options=-Xmx1g -XX:+UseParallelGC -Djava.io.tmpdir=.\n"
    )
    IO.delete(dest)
    val jpackage = file(sys.props("java.home")) / "bin" / "jpackage"
    val modules =
      "java.management.rmi,java.sql,jdk.jfr,jdk.management,jdk.unsupported,jdk.crypto.ec"
    val args = Seq(
      jpackage.getAbsolutePath,
      "--type",
      "app-image",
      "--name",
      "vow",
      "--input",
      input.getAbsolutePath,
      "--dest",
      dest.getAbsolutePath,
      "--main-jar",
      mainJar.getName,
      "--main-class",
      mainClass,
      "--add-modules",
      modules,
      "--jlink-options",
      "--strip-debug --no-header-files --no-man-pages --strip-native-commands --compress=zip-6",
      "--add-launcher",
      "tlc=" + tlc.getAbsolutePath,
      "--java-options",
      "-XX:TieredStopAtLevel=1",
      "--java-options",
      "-Dvow.z3=$APPDIR/z3",
      "--java-options",
      "-Dvow.tlc=$BINDIR/tlc"
    )
    if (Process(args).! != 0) sys.error("Failed to package the compiler")
    val root  = if (mac) dest / "vow.app" / "Contents" else dest / "vow"
    val bin   = root / (if (mac) "MacOS" else "bin")
    val app   = if (mac) root / "app" else root / "lib" / "app"
    val tools = target / "tools"
    IO.createDirectory(tools)
    link(tools / "tlc", bin / "tlc")
    link(tools / "z3", app / "z3")
    link(target / "vow", bin / "vow")
    target / "vow"
  }
}
