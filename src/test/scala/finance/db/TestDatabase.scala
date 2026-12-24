package finance.db

import java.util.concurrent.atomic.AtomicInteger
import java.util.UUID

import scala.util.Using

import cats.effect.*

import finance.config.DbConfig
import org.postgresql.ds.PGSimpleDataSource
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.{DockerImageName, MountableFile}
import skunk.Session

/**
  * A database with the empty tables of `db/migration` for each test, on a PostgreSQL that this JVM
  * starts once, in Docker.
  */
object TestDatabase {

  private val User     = "postgres"
  private val Password = UUID.randomUUID().toString // Docker opens the port to the local network
  private val Template = "finance"
  private val count    = AtomicInteger()

  val Migrations: List[String] = List(
    "V1__schema.sql",
    "V2__transaction_external_ids.sql",
    "V3__drop_old_account_key.sql"
  )

  // By tag and digest, so that it doesn't change by itself. Nothing proposes updates: do it when
  // production moves to another PostgreSQL version.
  private val Image =
    "postgres:19.0-alpine@sha256:6b82e2d3451fb17269ec8993e3aaad8e02f8d729c8c207a0a3cb83a3e938b6b8"

  // Testcontainers removes it when this JVM ends, even if that is a crash.
  private lazy val server: PostgreSQLContainer = {
    val container =
      PostgreSQLContainer(DockerImageName.parse(Image).asCompatibleSubstituteFor("postgres"))
        .withUsername(User)
        .withDatabaseName(User)
        .withPassword(Password)
    // Without fsync, which only protects against a crash; many tests connect at once.
    container.setCommand("postgres", "-c", "fsync=off", "-c", "max_connections=300")
    val _ = container.withCopyFileToContainer(
      MountableFile.forHostPath("src/main/resources/db/migration"),
      "/migration"
    )
    container.start()
    container
  }

  // Copying a finished database is much faster than creating the tables for each test.
  private lazy val template: String = {
    execute(User, s"CREATE DATABASE $Template")
    Migrations.foreach(migrate(Template, _))
    // A database with a connection can't be copied, so nobody may connect to this one any more.
    execute(User, s"ALTER DATABASE $Template WITH ALLOW_CONNECTIONS false")
    Template
  }

  /**
    * Runs one migration the way the README says to: with psql, so not inside a transaction.
    */
  def migrate(database: String, file: String): Unit = {
    val result = server.execInContainer(
      List("psql", "-U", User, "-d", database, "-v", "ON_ERROR_STOP=1", "-f", s"/migration/$file")*
    )
    if (result.getExitCode != 0) throw IllegalStateException(s"$file: ${result.getStderr}")
  }

  /**
    * Starts the server. Call it in `beforeAll`: the first start on a computer downloads the image,
    * which can take longer than a test may.
    */
  def start(): Unit = synchronized { val _ = template }

  /**
    * A pool on a new database, built from a `DbConfig` just as the application does it.
    */
  val pool: Resource[IO, Resource[IO, Session[IO]]] =
    database(s" TEMPLATE $template").flatMap(poolOn)

  /**
    * The name of a new database without any tables.
    */
  val empty: Resource[IO, String] = database("")

  def poolOn(name: String): Resource[IO, Resource[IO, Session[IO]]] =
    SessionPool.make[IO](
      DbConfig(
        host = server.getHost,
        port = server.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT),
        user = User,
        password = Some(Password),
        database = name,
        poolMax = 4
      )
    )

  private def database(options: => String): Resource[IO, String] =
    Resource.make(IO.blocking(create(options)))(name =>
      IO.blocking(execute(User, s"DROP DATABASE $name WITH (FORCE)"))
    )

  private def create(options: String): String = synchronized {
    val name = s"test_${count.incrementAndGet()}"
    execute(User, s"CREATE DATABASE $name$options")
    name
  }

  def execute(database: String, sql: String): Unit = {
    val source = PGSimpleDataSource()
    source.setServerNames(Array(server.getHost))
    source.setPortNumbers(Array(server.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT)))
    source.setDatabaseName(database)
    source.setUser(User)
    source.setPassword(Password)
    Using.resource(source.getConnection()) { connection =>
      Using.resource(connection.createStatement()) { statement =>
        val _ = statement.execute(sql)
      }
    }
  }

}
