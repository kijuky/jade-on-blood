// Blood で書いた FrontEnd を、オリジナルの JADE につないで確かめる
// 先にリポジトリの直下で build/echo と build/probe を作っておく（README を参照）
ThisBuild / scalaVersion := "3.10.1"

val jade = "io.github.kijuky" % "jade-4.6.0" % "2.0.0"

// JADE の側で WASM のエージェントを動かすものです。まだ公開されていないので、サブモジュールの jade のソースから作ります
lazy val `jade-wasm` =
  project
    .settings(
      publish / skip := true,
      Compile / unmanagedSourceDirectories :=
        Seq("jade-common", "jade-wasm-common", "jade-wasm").map(
          (ThisBuild / baseDirectory).value / "jade" / _ / "src/main/scala"
        ),
      libraryDependencies ++= Seq(
        jade,
        "org.scala-lang.modules" %% "scala-parser-combinators" % "2.5.0",
        "org.scodec" %% "scodec-core" % "2.3.3",
        "run.endive" % "runtime" % "1.3.1"
      )
    )

Global / concurrentRestrictions += Tags.limit(Tags.ForkedTestGroup, 4)

lazy val it =
  (project in file("."))
    .dependsOn(`jade-wasm` % Test)
    .settings(
      name := "jade-on-blood-it",
      scalacOptions ++= Seq("-deprecation", "-feature", "-Wunused:all"),
      publish / skip := true,
      libraryDependencies ++= Seq(
        jade % Test,
        "org.scalameta" %% "munit" % "1.3.7" % Test
      ),
      // jade.proto で書いた、対話の相手です
      Test / unmanagedSources ++= Seq("JadeDuetAgent", "JadeResponders").map(
        name => {
          baseDirectory.value / "jade/it/src/test/scala/io/github/kijuky/jade/dialogue" / s"$name.scala"
        }
      ),
      // JADE は JVM ごとの状態を持つので、スイートごとに別の JVM で動かす。同時に動かす数は、下の concurrentRestrictions
      Test / fork := true,
      Test / testForkedParallel := false,
      Test / testGrouping := Def.uncached {
        val options = (Test / forkOptions).value
        (Test / definedTests).value.map(suite => {
          Tests.Group(suite.name, Seq(suite), Tests.SubProcess(options))
        })
      },
      Test / javaOptions += {
        // 別の JVM で jade.Boot を動かすテストのため
        val converter = fileConverter.value
        val paths =
          (Test / fullClasspath).value.map(e => converter.toPath(e.data))
        s"-Djade.classpath=${paths.mkString(java.io.File.pathSeparator)}"
      },
      Test / javaOptions += s"-Dblood.build=${baseDirectory.value / ".." / "build"}",
      // 公開されている JADE 2.0.0 の HTTP の MTP は、JDK の中の XML の読み取り器を名指しで使う
      Test / javaOptions += "--add-exports=java.xml/com.sun.org.apache.xerces.internal.jaxp=ALL-UNNAMED",
      Test / javaOptions += s"-Djade.source=${baseDirectory.value / "jade"}"
    )
