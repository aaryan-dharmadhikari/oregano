val projectName = "oregano"
val Scala3 = "3.7.4"

val Java11 = JavaSpec.temurin("11")
val Java17 = JavaSpec.temurin("17")
val Java21 = JavaSpec.temurin("21")

Global / onChangedBuildSource := ReloadOnSourceChanges

inThisBuild(List(
    tlBaseVersion := "0.1",
    organization := "com.github.j-mie6",
    organizationName := "Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>",
    startYear := Some(2024),
    homepage := Some(url("https://github.com/j-mie6/oregano")),
    licenses := List("BSD-3-Clause" -> url("https://opensource.org/licenses/BSD-3-Clause")),
    versionScheme := Some("early-semver"),
    crossScalaVersions := Seq(Scala3),
    scalaVersion := Scala3,
    // CI Configuration
    tlCiReleaseBranches := Seq("main"),
    // This is a development fork: do not attempt a release publish on main.
    githubWorkflowPublishCond := Some("github.event.repository.fork == false"),
    tlCiScalafmtCheck := false,
    tlCiHeaderCheck := true,
    githubWorkflowJavaVersions := Seq(Java11, Java17, Java21),
    // Build pushes to the release/integration branches only. Feature branches get
    // their CI from the pull_request event, so a PR push does not start two
    // identical concurrent runs (which used to cancel each other on Native).
    githubWorkflowTargetBranches := Seq("main", "staging/integration"),
))

lazy val root = tlCrossRootProject.aggregate(oregano)

lazy val oregano = crossProject(JVMPlatform, JSPlatform, NativePlatform)
    .withoutSuffixFor(JVMPlatform)
    .crossType(CrossType.Full)
    .in(file("oregano"))
    .settings(
        name := projectName,
        headerLicenseStyle := HeaderLicenseStyle.SpdxSyntax,
        headerEmptyLine := false,

        libraryDependencies ++= Seq(
            "com.github.j-mie6" %%% "parsley" % "5.0.0-M19",
            //"com.github.j-mie6" %%% "parsley-debug" % "5.0.0-M19",
            "org.typelevel" %%% "cats-collections-core" % "0.9.10",
            "org.scalatest" %%% "scalatest" % "3.2.19" % Test,
            "org.scalatestplus" %%% "scalacheck-1-18" % "3.2.19.0" % Test,
        ),

        Test / testOptions += Tests.Argument(TestFrameworks.ScalaTest, "-oI"),
        scalacOptions += "-Yexplicit-nulls",
    )
    .jsSettings(
        libraryDependencies += "org.scala-lang" %% "scala3-library" % scalaVersion.value,
        // Scala.js does not ship OpenJDK's `java.util.regex`; the port it does provide
        // disagrees with it on edge cases (notably what a group inside a repetition
        // captures after an iteration that matched empty: OpenJDK keeps (0,0), the port
        // reports unset). A java-oracle suite run against that port is testing the port,
        // not Oregano, so those suites are JVM-only. Everything that does not compare
        // against java is still exercised on JS.
        Test / unmanagedSources / excludeFilter := {
            // the suites that compare capture spans against java on empty-iteration edge
            // cases; `InvariantGenerators` is only a helper and stays
            val javaOracle = Set(
                "StagedProgCaptureDifferentialTests.scala",
                "BackoffsCompletenessProperties.scala",
                "CaptureSanityProperties.scala",
                "DeterminismProperties.scala",
                "RegexPropertyTests.scala"
            )
            new sbt.io.SimpleFilter(javaOracle.contains)
        }
    )
    .nativeSettings(
        // Same reason as the JS block above, and now with evidence: Scala Native's
        // `java.util.regex` is a port, and it disagrees with OpenJDK exactly where the JS port
        // does. CI's native leg fails `BackoffsCompletenessProperties` on `(a*)*b` over "ab":
        // the port says group 1 is (0,1), OpenJDK says (1,1) -- the same as this engine. A
        // java-oracle suite run against a port tests the port, so those suites stay JVM-only.
        Test / unmanagedSources / excludeFilter := {
            val javaOracle = Set(
                "StagedProgCaptureDifferentialTests.scala",
                "BackoffsCompletenessProperties.scala",
                "CaptureSanityProperties.scala",
                "DeterminismProperties.scala",
                "RegexPropertyTests.scala"
            )
            new sbt.io.SimpleFilter(javaOracle.contains)
        }
    )
    .jvmSettings(
        // runtime multi-stage programming (scala.quoted.staging) is JVM-only; used only by
        // the opt-in StagedRuntimePBT suite in oregano/jvm/src/test (off by default).
        libraryDependencies += "org.scala-lang" %% "scala3-staging" % scalaVersion.value % Test
    )

lazy val benchmark = project
  .in(file("benchmark"))
  .enablePlugins(JmhPlugin)
  .dependsOn(oregano.jvm)
  .settings(
    name := "oregano-benchmark",
    scalaVersion := Scala3,
    fork := true,
    libraryDependencies ++= Seq(
      "org.openjdk.jmh" % "jmh-core" % "1.37",
      "org.openjdk.jmh" % "jmh-generator-annprocess" % "1.37"
    ),
    // These benchmarks target the linear/RE2 staged engine via `matchesLinear`, which is
    // currently NOT wired into the `Regex` trait (the linear staging block in macro.scala
    // is commented out), so they don't compile. Exclude them so the rest of the benchmark
    // module builds and runs. Remove from this list once the linear engine is re-enabled.
    Compile / unmanagedSources / excludeFilter := {
      val disabled = Set(
        "LinearMatchBenchmark.scala", "BranchingBenchmark.scala",
        "LoopBenchmark.scala", "ScalingBenchmark.scala", "EvalBenchmarks.scala"
      )
      new sbt.io.SimpleFilter(disabled.contains)
    }
  )
