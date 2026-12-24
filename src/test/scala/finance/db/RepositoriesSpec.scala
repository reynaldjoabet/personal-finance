package finance.db

import java.time.{Instant, YearMonth}

import cats.effect.*
import cats.syntax.all.*

import finance.domain.*
import munit.CatsEffectSuite
import skunk.codec.all.*
import skunk.implicits.*

final class RepositoriesSpec extends CatsEffectSuite {

  import Fixtures.*

  override def beforeAll(): Unit = TestDatabase.start()

  test("an email can be registered once, also by many callers at the same time") {
    TestDatabase.pool.use { pool =>
      val users = Users.make[IO](pool)
      for {
        results <- users.register(email, name, hash).parReplicateA(20)
        stored  <- users.findCredentials(email)
      } yield {
        assertEquals(results.count(_.isDefined), 1)
        assertEquals(stored.map(_._1), results.flatten.headOption)
        assertEquals(stored.map(_._2.value), Some(hash.value))
      }
    }
  }

  test("storing an account again keeps its id and updates the balance") {
    TestDatabase.pool.use { pool =>
      val accounts = Accounts.make[IO](pool)
      for {
        user   <- newUser(Users.make[IO](pool), email)
        first  <- accounts.upsert(account(user, ExternalId("acc-1"), 100L))
        second <- accounts.upsert(account(user, ExternalId("acc-1"), 250L))
        stored <- accounts.listFor(user)
      } yield {
        assertEquals(second.value, first.value)
        assertEquals(stored.map(a => (a.id.value, a.balance.value)), List((first.value, 250L)))
      }
    }
  }

  test("one user's account can't be changed by another user who connects the same one") {
    TestDatabase.pool.use { pool =>
      val (users, accounts) = (Users.make[IO](pool), Accounts.make[IO](pool))
      for {
        ada    <- newUser(users, email)
        bob    <- newUser(users, Email("bob@example.com"))
        _      <- accounts.upsert(account(ada, ExternalId("joint"), 100L))
        _      <- accounts.upsert(account(bob, ExternalId("joint"), 999L))
        stored <- accounts.listFor(ada)
      } yield assertEquals(stored.map(_.balance.value), List(100L))
    }
  }

  test("a transaction is stored once, whatever id we generate for it") {
    TestDatabase.pool.use { pool =>
      val transactions = Transactions.make[IO](pool)
      for {
        user   <- newUser(Users.make[IO](pool), email)
        id     <- Accounts.make[IO](pool).upsert(account(user, ExternalId("acc-1"), 0L))
        tx      = (ext: String) => transaction(id, ext, "2026-03-05", -500L, None)
        first  <- transactions.insertAll(List(tx("a"), tx("b"), tx("b")))
        second <- transactions.insertAll(List(tx("a"), tx("b"), tx("c")))
        none   <- transactions.insertAll(Nil)
      } yield assertEquals((first, second, none), (2, 1, 0))
    }
  }

  test("text that is special in an array literal is stored unchanged") {
    val merchants =
      List("""A "quoted", {odd} \ name""", "NULL", " spaces ", "Café ☕", "it's").map(
        Merchant.assume
      )
    TestDatabase.pool.use { pool =>
      for {
        user <- newUser(Users.make[IO](pool), email)
        id   <- Accounts.make[IO](pool).upsert(account(user, ExternalId("acc-1"), 0L))
        txs   = merchants.zipWithIndex.map { (merchant, i) =>
                val label = Option.when(i > 0)(CategoryLabel.assume(merchant.value))
                transaction(id, s"tx-$i", "2026-03-05", 1L, label, merchant)
              }
        _      <- Transactions.make[IO](pool).insertAll(txs)
        stored <- pool.use(
                    _.execute(
                      sql"SELECT merchant, category FROM transactions ORDER BY external_id"
                        .query(Codecs.merchant *: Codecs.category.opt)
                    )
                  )
      } yield assertEquals(
        stored.map((merchant, label) => (merchant.value, label.map(_.value))),
        txs.map(t => (t.merchant.value, t.category.map(_.value)))
      )
    }
  }

  test("monthly totals cover whole months, and only the user's own transactions") {
    val food = CategoryLabel("food")
    TestDatabase.pool.use { pool =>
      val (users, accounts, transactions) =
        (Users.make[IO](pool), Accounts.make[IO](pool), Transactions.make[IO](pool))
      for {
        ada  <- newUser(users, email)
        bob  <- newUser(users, Email("bob@example.com"))
        adas <- accounts.upsert(account(ada, ExternalId("acc-1"), 0L))
        bobs <- accounts.upsert(account(bob, ExternalId("acc-2"), 0L))
        _    <- transactions.insertAll(
               List(
                 transaction(adas, "1", "2026-01-31", -1L, Some(food)), // the day before
                 transaction(adas, "2", "2026-02-01", -200L, Some(food)),
                 transaction(adas, "3", "2026-02-28", -300L, Some(food)),
                 transaction(adas, "4", "2026-02-15", 50L, Some(food)),
                 transaction(adas, "5", "2026-03-31", 1000L, None),
                 transaction(adas, "6", "2026-04-01", -1L, Some(food)), // the day after
                 transaction(bobs, "7", "2026-02-10", -9999L, Some(food))
               )
             )
        totals <- transactions.monthlyTotals(ada, YearMonth.of(2026, 2), YearMonth.of(2026, 3))
      } yield assertEquals(
        totals,
        List(
          MonthlyCategoryTotal(YearMonth.of(2026, 2), Some(food), 50L, 500L, 3),
          MonthlyCategoryTotal(YearMonth.of(2026, 3), None, 1000L, 0L, 1)
        )
      )
    }
  }

  test("new TrueLayer tokens replace the old ones, and can be deleted") {
    TestDatabase.pool.use { pool =>
      val tokens = TrueLayerTokens.make[IO](pool)
      val first  = TlTokens("a1", "r1", Instant.parse("2026-01-01T00:00:00Z"), Some("info"))
      val second = TlTokens("a2", "r2", Instant.parse("2026-01-02T00:00:00Z"), None)
      for {
        user    <- newUser(Users.make[IO](pool), email)
        _       <- tokens.upsert(user, first)
        _       <- tokens.upsert(user, second)
        stored  <- tokens.find(user)
        _       <- tokens.delete(user)
        deleted <- tokens.find(user)
      } yield {
        assertEquals(stored, Some(second))
        assertEquals(deleted, None)
      }
    }
  }

  test("connections have time limits") {
    TestDatabase.pool.use { pool =>
      pool
        .use(_.unique(sql"SELECT current_setting('statement_timeout')".query(text)))
        .assertEquals("10s")
    }
  }

}
