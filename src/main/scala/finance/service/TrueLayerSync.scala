package finance.service

import java.time.{LocalDate, ZoneOffset}

import cats.effect.*
import cats.syntax.all.*

import finance.db.{Accounts, TlTokens, Transactions, TrueLayerTokens}
import finance.domain.*
import finance.truelayer.TrueLayer
import org.typelevel.log4cats.Logger

/**
  * On-demand sync from TrueLayer into our DB. Pulls the user's accounts, then transactions for each
  * account over the last `windowDays` days, refreshes the access token if it's expired or within
  * the safety window, and persists via the `Accounts` / `Transactions` repos.
  *
  * Malformed rows from TrueLayer are skipped with a warning rather than failing the whole sync —
  * partial progress beats none.
  */
trait TrueLayerSync[F[_]] {

  def syncUser(
      userId: UserId,
      windowDays: Int = 90
  ): F[Either[TrueLayerSync.Error, TrueLayerSync.Result]]

}

object TrueLayerSync {

  /**
    * `transactionsInserted` counts only the transactions that were new.
    */
  final case class Result(accountsUpserted: Int, transactionsInserted: Int, skipped: Int) {

    def plus(other: Result): Result = Result(
      accountsUpserted + other.accountsUpserted,
      transactionsInserted + other.transactionsInserted,
      skipped + other.skipped
    )

  }

  /**
    * What the caller can act on. A failing call to TrueLayer or to the database is raised instead.
    */
  enum Error derives CanEqual {
    case NotConnected
  }

  /**
    * Refresh ~60s before actual expiry so a slow round-trip can't expire mid-call.
    */
  private val refreshSkewSeconds: Long = 60L

  def make[F[_]: Async: Logger](
      tl: TrueLayer[F],
      tokens: TrueLayerTokens[F],
      accounts: Accounts[F],
      transactions: Transactions[F]
  ): TrueLayerSync[F] =
    new TrueLayerSync[F] {

      def syncUser(userId: UserId, windowDays: Int = 90): F[Either[Error, Result]] =
        tokens.find(userId).flatMap {
          case None         => Either.left[Error, Result](Error.NotConnected).pure[F]
          case Some(stored) =>
            for {
              active <- freshAccess(userId, stored)
              access  = TrueLayer.AccessToken(active.accessToken)
              raw    <- tl.listAccounts(access)
              now    <- Async[F].realTimeInstant
              to      = now.atZone(ZoneOffset.UTC).toLocalDate
              from    = to.minusDays(windowDays.toLong)
              result <- raw.foldLeftM(Result(0, 0, 0)) { (total, account) =>
                          syncAccount(userId, access, from, to, account).map(total.plus)
                        }
            } yield Right(result)
        }

      private def syncAccount(
          userId: UserId,
          access: TrueLayer.AccessToken,
          from: LocalDate,
          to: LocalDate,
          raw: TrueLayer.RawAccount
      ): F[Result] =
        tl.balance(access, raw.account_id)
          .map(
            _.toRight("no balance").flatMap(TrueLayer.toDomainAccount(userId, raw, _))
          )
          .flatMap {
            case Left(err) =>
              Logger[F].warn(s"skipping account ${raw.account_id}: $err").as(Result(0, 0, 1))
            case Right(account) =>
              for {
                // Not account.id: an account we already have keeps the id it was first stored under.
                accountId  <- accounts.upsert(account)
                rawTxs     <- tl.listTransactions(access, account.externalId.value, from, to)
                (bad, good) = rawTxs.partitionMap { r =>
                                TrueLayer
                                  .toDomainTransaction(accountId, account.currency, r)
                                  .left
                                  .map(err => (r, err))
                              }
                _ <- bad.traverse_ { (r, err) =>
                       Logger[F].warn(s"skipping tx ${r.transaction_id}: $err")
                     }
                inserted <- transactions.insertAll(good)
              } yield Result(1, inserted, bad.size)
          }

      private def freshAccess(userId: UserId, current: TlTokens): F[TlTokens] =
        Async[F].realTimeInstant.flatMap { now =>
          if (current.expiresAt.isAfter(now.plusSeconds(refreshSkewSeconds))) current.pure[F]
          else tl.refresh(current.refreshToken).flatTap(tokens.upsert(userId, _))
        }
    }

}
