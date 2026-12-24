package finance.service

import java.time.{Instant, LocalDate}

import cats.effect.*

import finance.db.*
import finance.domain.*
import finance.truelayer.TrueLayer
import munit.CatsEffectSuite
import org.http4s.Uri
import org.typelevel.log4cats.slf4j.Slf4jLogger
import org.typelevel.log4cats.Logger

final class TrueLayerSyncSpec extends CatsEffectSuite {

  private given Logger[IO] = Slf4jLogger.getLogger[IO]

  override def beforeAll(): Unit = TestDatabase.start()

  /**
    * One account with `count` transactions, dated now. Like the real API, it gives a transaction a
    * new `transaction_id` in every answer.
    */
  private def bank(count: Ref[IO, Int]): TrueLayer[IO] = new TrueLayer[IO] {

    def authorizeUrl(state: String): Uri            = Uri()
    def exchangeCode(code: String): IO[TlTokens]    = IO.raiseError(AssertionError("not used"))
    def refresh(refreshToken: String): IO[TlTokens] = IO.raiseError(AssertionError("not used"))

    def listAccounts(token: TrueLayer.AccessToken): IO[List[TrueLayer.RawAccount]] = IO.pure(
      List(
        TrueLayer.RawAccount(
          account_id = "acc-1",
          account_type = "TRANSACTION",
          currency = "GBP",
          display_name = "Current"
        )
      )
    )

    def balance(token: TrueLayer.AccessToken, id: String): IO[Option[TrueLayer.RawBalance]] =
      IO.pure(Some(TrueLayer.RawBalance("GBP", BigDecimal("1161.2"))))

    def listTransactions(
        token: TrueLayer.AccessToken,
        accountExternalId: String,
        from: LocalDate,
        to: LocalDate
    ): IO[List[TrueLayer.RawTransaction]] =
      for {
        n   <- count.get
        now <- IO.realTimeInstant
      } yield raw(None, now) :: List.tabulate(n)(i => raw(Some(s"txn-$i"), now))

    private def raw(stableId: Option[String], now: Instant) = TrueLayer.RawTransaction(
      transaction_id = Uuid.next().toString,
      normalised_provider_transaction_id = stableId,
      provider_transaction_id = None,
      timestamp = now,
      description = "Shop",
      amount = BigDecimal("-12.34"),
      currency = "GBP",
      transaction_category = Some("PURCHASE")
    )

  }

  test("a second sync stores only the new transactions, and the summary counts each one once") {
    TestDatabase.pool.use { pool =>
      val (accounts, transactions) = (Accounts.make[IO](pool), Transactions.make[IO](pool))
      val tokens                   = TrueLayerTokens.make[IO](pool)
      for {
        count <- Ref.of[IO, Int](2)
        sync   = TrueLayerSync.make[IO](bank(count), tokens, accounts, transactions)
        user  <- Fixtures.newUser(Users.make[IO](pool), Fixtures.email)
        now   <- IO.realTimeInstant
        _     <- tokens.upsert(user, TlTokens("a", "r", now.plusSeconds(3600), None))

        first  <- sync.syncUser(user)
        _      <- count.set(3)
        second <- sync.syncUser(user)
        stored <- accounts.listFor(user)
        months <- Analytics.make[IO](transactions).lastNMonths(user, 6)
      } yield {
        assertEquals(first, Right(TrueLayerSync.Result(1, 2, 1)))
        assertEquals(second, Right(TrueLayerSync.Result(1, 1, 1)))
        assertEquals(months.map(_.outflowMinor).sum, 3L * 1234L)
        assertEquals(months.size, 6)
        assertEquals(stored.map(_.balance.value), List(116120L))
      }
    }
  }

  test("a user who hasn't connected TrueLayer gets NotConnected") {
    TestDatabase.pool.use { pool =>
      for {
        count  <- Ref.of[IO, Int](0)
        user   <- Fixtures.newUser(Users.make[IO](pool), Fixtures.email)
        result <- TrueLayerSync
                    .make[IO](
                      bank(count),
                      TrueLayerTokens.make[IO](pool),
                      Accounts.make[IO](pool),
                      Transactions.make[IO](pool)
                    )
                    .syncUser(user)
      } yield assertEquals(result, Left(TrueLayerSync.Error.NotConnected))
    }
  }

}
