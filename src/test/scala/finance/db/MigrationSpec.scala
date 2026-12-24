package finance.db

import java.time.YearMonth

import cats.effect.*

import finance.domain.*
import munit.CatsEffectSuite
import skunk.codec.all.*
import skunk.implicits.*

/**
  * Upgrading a database that already has data in it.
  */
final class MigrationSpec extends CatsEffectSuite {

  import Fixtures.transaction

  private val List(v1, v2, v3) = TestDatabase.Migrations.runtimeChecked
  private val user             = "00000000-0000-7000-8000-000000000001"
  private val account          = "00000000-0000-7000-8000-000000000002"

  override def beforeAll(): Unit = TestDatabase.start()

  // The statements of the release before V2.
  private def oldTransaction(on: String, amount: Long, merchant: String): String =
    s"""INSERT INTO transactions (account_id, occurred_on, amount_minor, currency, merchant)
       |VALUES ('$account', '$on', $amount, 'GBP', '$merchant')""".stripMargin

  private val oldAccount: String =
    s"""INSERT INTO accounts (id, user_id, provider, external_id, kind, currency, balance_minor)
       |VALUES ('$account', '$user', 'truelayer', 'acc-1', 'checking', 'GBP', 100)
       |ON CONFLICT (provider, external_id) DO UPDATE SET balance_minor = EXCLUDED.balance_minor
       |""".stripMargin

  test("stored data is kept, and the next sync doesn't store it a second time") {
    TestDatabase.empty.use { db =>
      val upgrade = IO.blocking {
        TestDatabase.migrate(db, v1)
        TestDatabase.execute(
          db,
          s"""INSERT INTO users (id, email, display_name, password_hash)
             |VALUES ('$user', 'ada@example.com', 'Ada', 'hash')""".stripMargin
        )
        TestDatabase.execute(db, oldAccount)
        TestDatabase.execute(db, oldTransaction("2026-01-10", -100L, "Older than the sync"))
        TestDatabase.execute(db, oldTransaction("2026-03-05", -350L, "Coffee"))
        TestDatabase.execute(db, oldTransaction("2026-03-05", -350L, "Coffee"))
        TestDatabase.migrate(db, v2)
        TestDatabase.migrate(db, v2) // it can be run again
        // The old release is still running.
        TestDatabase.execute(db, oldAccount)
        TestDatabase.execute(db, oldTransaction("2026-03-06", -999L, "Shop"))
        TestDatabase.migrate(db, v3)
      }
      val id     = AccountId.assume(java.util.UUID.fromString(account))
      val coffee = Merchant("Coffee")
      // A third coffee that day, and one of another amount, were not stored before.
      def synced = List(
        transaction(id, "a", "2026-03-05", -350L, None, coffee),
        transaction(id, "b", "2026-03-05", -350L, None, coffee),
        transaction(id, "c", "2026-03-05", -350L, None, coffee),
        transaction(id, "d", "2026-03-05", -400L, None, coffee),
        transaction(id, "e", "2026-03-06", -999L, None)
      )
      upgrade *> TestDatabase.poolOn(db).use { pool =>
        val transactions = Transactions.make[IO](pool)
        for {
          first  <- transactions.insertAll(synced)
          second <- transactions.insertAll(synced)
          legacy <-
            pool.use(
              _.execute(
                sql"SELECT merchant::text FROM transactions WHERE external_id LIKE 'legacy:%'"
                  .query(text)
              )
            )
          totals <- transactions.monthlyTotals(
                      UserId.assume(java.util.UUID.fromString(user)),
                      YearMonth.of(2026, 1),
                      YearMonth.of(2026, 3)
                    )
        } yield {
          assertEquals((first, second), (2, 0))
          assertEquals(legacy, List("Older than the sync"))
          assertEquals(totals.map(t => (t.outflowMinor, t.count)), List((100L, 1), (2449L, 5)))
        }
      }
    }
  }

}
