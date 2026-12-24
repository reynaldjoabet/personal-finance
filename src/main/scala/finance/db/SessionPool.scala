package finance.db

import cats.effect.*
import cats.effect.std.Console
import fs2.io.net.Network

import finance.config.DbConfig
import org.typelevel.otel4s.metrics.MeterProvider
import org.typelevel.otel4s.trace.TracerProvider
import skunk.Session

/**
  * The connection pool that all repositories share.
  */
object SessionPool {

  /**
    * Limits the server applies to every connection, so that a stuck query or a forgotten open
    * transaction can't hold its connection and locks forever.
    */
  private val timeouts: Map[String, String] = Map(
    "statement_timeout"                   -> "10s",
    "lock_timeout"                        -> "5s",
    "idle_in_transaction_session_timeout" -> "30s"
  )

  def make[F[_]: {Temporal, Network, Console}](
      cfg: DbConfig
  ): Resource[F, Resource[F, Session[F]]] = {
    given TracerProvider[F] = TracerProvider.noop[F]
    given MeterProvider[F]  = MeterProvider.noop[F]

    val builder = Session
      .Builder[F]
      .withHost(cfg.host)
      .withPort(cfg.port)
      .withDatabase(cfg.database)
      .withConnectionParameters(Session.DefaultConnectionParameters ++ timeouts)

    cfg.password
      .fold(builder.withUser(cfg.user))(builder.withUserAndPassword(cfg.user, _))
      .pooled(cfg.poolMax)
  }

}
