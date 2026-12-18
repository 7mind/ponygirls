import sbt.*
import sbt.Keys.*

/** A suite that gets a test group of its own while groups remain; `reason` records why it is slow. */
final case class IsolatedSuite(name: String, reason: String)

/** Grouped test run: group i forks its own test JVM against `databases(i)`, a JDBC URL no other group uses. */
final case class TestGrouping(databases: Seq[String], seed: Long) {
  require(databases.nonEmpty && databases.distinct.size == databases.size, "test groups need distinct databases")
}

object TestGroups {
  // sbt's JUnit writer emits a canceled ScalaTest case as a pass. Inspect the runner's counts while
  // the distinction still exists. Keep the original result and logging for failures and errors.
  def requireComplete(output: Tests.Output): Tests.Output = {
    val skipped = output.events.iterator.collect {
      case (suite, counts) if counts.skippedCount + counts.ignoredCount + counts.canceledCount + counts.pendingCount > 0 => suite
    }.toList
    if (skipped.nonEmpty) sys.error("Skipped, ignored, canceled or pending tests in: " + skipped.sorted.mkString(", "))
    output
  }

  // distage-testkit scans the classpath once and freezes a JVM-wide registry. A fresh registry for
  // each selected ScalaTest suite plus a class guard in that suite keeps testOnly and the DB lanes exact.
  private val OwnerPrefix = "test-fixture:"
  val oneForkPerFixture = Tags.customLimit(_.forall { case (tag, count) => count <= 1 || !tag.name.startsWith(OwnerPrefix) })

  def isolateTestkit(groups: Seq[Tests.Group]): Seq[Tests.Group] = groups.flatMap { group =>
    val (specs, others) = group.tests.partition(_.fingerprint match {
      case fingerprint: sbt.testing.SubclassFingerprint => fingerprint.superclassName == "org.scalatest.Suite"
      case _ => false
    })
    if (specs.isEmpty) Seq(group)
    else {
      val owned = group.withTags(group.tags :+ (Tags.Tag(OwnerPrefix + group.name) -> 1))
      val forks = specs.map(spec => owned.withName(group.name + ":" + spec.name).withTests(Seq(spec)))
      if (others.isEmpty) forks else owned.withTests(others) +: forks
    }
  }

  /** Partitions suites into at most `groupCount` groups. While groups remain, each isolated suite gets its own group; all
    * other suites go round-robin over the rest, in sorted order (seed 0) or shuffled by `seed`. Inside a group, suites keep
    * their order in `tests` (the serial run's order), so no pair runs in an order the serial run does not use. Fails unless
    * every suite is in exactly one group. */
  def assign(tests: Seq[TestDefinition], isolated: Seq[IsolatedSuite], groupCount: Int, seed: Long): Seq[Seq[TestDefinition]] = {
    require(groupCount >= 1, "test group count must be positive")
    val names = tests.map(_.name)
    require(names.nonEmpty && names.distinct.size == names.size, "empty or duplicate test inventory")
    val isolatedNames = isolated.map(_.name)
    require(isolatedNames.distinct.size == isolatedNames.size, "duplicate isolated suite")
    val undiscovered = isolatedNames.filterNot(names.toSet)
    require(undiscovered.isEmpty, "isolated suites not discovered: " + undiscovered.mkString(", "))
    val others = names.filterNot(isolatedNames.toSet).sorted
    val ordered = if (seed == 0L) others else new scala.util.Random(seed).shuffle(others)
    val (dedicated, shared) = if (groupCount > isolatedNames.size) (isolatedNames, ordered) else (Nil, isolatedNames ++ ordered)
    val sharedCount = groupCount - dedicated.size
    val roundRobin = (0 until sharedCount).map(g => shared.zipWithIndex.collect { case (name, i) if i % sharedCount == g => name })
    val position = names.zipWithIndex.toMap
    val byName = tests.map(test => test.name -> test).toMap
    val groups = (dedicated.map(Seq(_)) ++ roundRobin).filter(_.nonEmpty).map(_.sortBy(position).map(byName))
    val grouped = groups.flatten.map(_.name)
    require(grouped.sorted == names.sorted, "test groups must contain every discovered suite exactly once")
    groups
  }
}

/** Settings that run a configuration's suites as concurrent forked groups: group i is one test JVM whose environment gets
  * `environments(i)`, the variables of a database or a server that no other group uses. Suites inside a group stay serial. A group
  * holding a `serial` suite runs while no other task runs (for suites whose own deadlines are CPU-bound, such as a child JVM that must
  * finish within seconds, or a case of minutes that takes half of its bound and more once other groups run beside it). */
object TestGroupSettings {
  private val ExclusiveGroup = Tags.Tag("exclusive-test-group")

  /** `Test` in groups on databases: group i's environment variable `databaseVariable` is `grouping.databases(i)`. */
  def apply(grouping: TestGrouping, groupPrefix: String, isolated: Seq[IsolatedSuite], serial: Seq[IsolatedSuite], databaseVariable: String): Seq[Setting[?]] =
    of(Test, _ => true, grouping.databases.map(database => Map(databaseVariable -> database)), grouping.seed, groupPrefix, isolated, serial)

  /** The general form. The groups hold the suites of `configuration` that `suite` keeps: a configuration that runs a part of the test
    * sources by a filter discovers every class of them, and only its own suites take a place in a group. */
  def of(configuration: Configuration, suite: String => Boolean, environments: Seq[Map[String, String]], seed: Long, groupPrefix: String, isolated: Seq[IsolatedSuite], serial: Seq[IsolatedSuite]): Seq[Setting[?]] = {
    require(environments.nonEmpty && environments.distinct.size == environments.size, "test groups need distinct environments")
    Seq(
      configuration / testGrouping := Def.uncached {
        val tests = (configuration / definedTests).value.filter(test => suite(test.name))
        val fork = (configuration / forkOptions).value
        val log = streams.value.log
        val groups = TestGroups.assign(tests, isolated, environments.size, seed)
        def exclusive(group: Seq[TestDefinition]) = group.exists(test => serial.exists(_.name == test.name))
        val (alone, concurrent) = groups.partition(exclusive)
        (concurrent ++ alone).zipWithIndex.map { case (group, i) =>
          val name = groupPrefix + "-g" + i
          log.info(name + ": " + group.map(_.name).mkString(" "))
          val tags = if (exclusive(group)) Seq(ExclusiveGroup -> 1) else Nil
          Tests.Group(name, group, Tests.SubProcess(fork.withEnvVars(fork.envVars ++ environments(i))), tags)
        }
      },
      configuration / parallelExecution := true,
      configuration / testForkedParallel := false,
      // sbt 2.0.12 defaultRestrictions with the forked-test-group limit (default 1) raised to the group count.
      Global / concurrentRestrictions := Seq(Tags.limitAll(EvaluateTask.SystemProcessors), Tags.limit(Tags.ForkedTestGroup, environments.size), Tags.exclusiveGroup(Tags.Clean), Tags.exclusive(ExclusiveGroup), TestGroups.oneForkPerFixture)
    )
  }
}
