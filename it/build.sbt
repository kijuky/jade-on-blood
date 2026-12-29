// Blood で書いた FrontEnd を、本物の JADE につないで確かめる
// 先にリポジトリの直下で build/echo と build/probe を作っておく（README を参照）
lazy val it =
  (project in file("."))
    .settings(
      name := "jade-on-blood-it",
      scalaVersion := "3.10.1",
      scalacOptions ++= Seq("-deprecation", "-feature", "-Wunused:all"),
      publish / skip := true,
      libraryDependencies ++= Seq(
        "io.github.kijuky" % "jade-4.6.0" % "2.0.0" % Test,
        "org.scalameta" %% "munit" % "1.3.7" % Test
      ),
      // JADE は JVM ごとの状態を持つので、sbt とは別の JVM で、1 つずつ動かす
      Test / fork := true,
      Test / testForkedParallel := false,
      Test / javaOptions += {
        // 別の JVM で jade.Boot を動かすテストのため
        val converter = fileConverter.value
        val paths =
          (Test / fullClasspath).value.map(e => converter.toPath(e.data))
        s"-Djade.classpath=${paths.mkString(java.io.File.pathSeparator)}"
      },
      Test / javaOptions += s"-Dblood.build=${baseDirectory.value / ".." / "build"}"
    )
