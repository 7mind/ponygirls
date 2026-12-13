package chronicle

final class PostgresHeldServingTest extends HeldServingContract(PostgresPiecesPreparationFixture) {
  def readers(f: PiecesPreparationContract.Fixture,archive: SessionArchive,config: Config) = {
    val pg=archive.asInstanceOf[PostgresArchive]; val settings=SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline,SearchDoor.Scan.Exact)
    (new PostgresManifestSearch(pg,settings,ManifestSearchAdapter.clock),ManifestArchiveRanks.postgres(pg,config.indexingPolicy,settings,ManifestSearchAdapter.clock))
  }
  override def seed(archive: SessionArchive,generation: java.util.UUID): Unit = archive.asInstanceOf[PostgresArchive].db.transaction { c =>
    assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=CASE WHEN ordinal=0 THEN NULL ELSE 37 END WHERE generation=?",generation),2)
  }
  def tiedMessages=List("n1","n0")
  def aggregateFence(t: Plant,change: () => Unit)=(t.door,ReadBudget.admitted(new ReadAdmission { def consume(n: Long): Unit=change() }))
  def observeBodies[A](t: Plant)(work: (ManifestArchiveInterfaces.Joined,() => Int,() => Int) => A): A = {
    val source=new SourceProbe
    java.sql.DriverManager.registerDriver(source)
    try {
      val traced=t.deployed.copy(jdbcUrl=source.url(t.deployed.jdbcUrl))
      scala.util.Using.resource(Fixtures.database(traced,IndexProfileCatalog.current(t.deployed))) { db =>
        val settings=SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline,SearchDoor.Scan.Exact)
        val joined=ManifestArchiveRanks.postgres(new PostgresArchive(db,t.deployed),t.deployed.indexingPolicy,settings,ManifestSearchAdapter.clock)
        def bodies(): Int = {
          val events=source.observations
          val projections=events.collect {
            case SourceEvent.Query(sql,columns) if sql.contains("FROM ch_chunks") || sql.contains("JOIN ch_chunks") =>
              sql -> columns
          }.toMap
          // Resolve JDBC's one-based positional getters against the actual result projection.
          // A bind query can touch ch_chunks without returning any body column.
          events.count {
            case SourceEvent.Payload(sql,column) => projections.get(sql).exists { columns =>
              val label=column.toIntOption.fold[Option[String]](Some(column))(position=>columns.lift(position-1))
              label.exists(_.equalsIgnoreCase("value")) && columns.exists(_.equalsIgnoreCase("value"))
            }
            case _ => false
          }
        }
        def bound()=source.observations.count {
          case SourceEvent.Query(_,columns) => columns.contains("posting_id") && columns.contains("tie_ordinal")
          case _ => false
        }
        work(joined,()=>bodies(),()=>bound())
      }
    } finally java.sql.DriverManager.deregisterDriver(source)
  }
  def damage(archive: SessionArchive,id: java.util.UUID,wrong: Boolean): Unit = archive.asInstanceOf[PostgresArchive].db.transaction { c =>
    val sql=if(wrong) "UPDATE ch_search_chunks SET revision=revision+1 WHERE id=?" else "DELETE FROM ch_search_chunks WHERE id=?"
    assertEquals(Sql.exec(c,sql,id),1)
  }
  test("the physical terminal row must name the same stage as its checkpoint") { restored { t =>
    val db=t.f.archive.asInstanceOf[PostgresArchive].db
    assertEquals(db.transaction(c=>Sql.exec(c,"UPDATE ch_held_restore_preparation SET stage_id=? WHERE session_id=? AND attempt=?",
      java.util.UUID.randomUUID().toString,t.p.row.cursor.session,t.p.row.cursor.attempt)),1)
    assertEquals(intercept[DomainError](hit(t.door)).code,"projection")
  }}
  def claimCarried(archive: SessionArchive,id: java.util.UUID,child: java.util.UUID): Unit = archive.asInstanceOf[PostgresArchive].db.transaction { c =>
    assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET generation=?,revision=2 WHERE id=?",child,id),1)
  }
  def lane(archive: SessionArchive)=new PostgresHeldRestoreSwitch(archive.asInstanceOf[PostgresArchive].db)
}
