package finance.db

import cats.effect.*
import cats.syntax.all.*

import finance.domain.*
import skunk.*
import skunk.implicits.*

trait Accounts[F[_]] {

  def listFor(user: UserId): F[List[Account]]

  /**
    * Store the account, or update its balance when this user already has it. Returns the id it is
    * stored under, which for an existing account is not `account.id`.
    */
  def upsert(account: Account): F[AccountId]

}

object Accounts {

  import Codecs.{account as accountC, accountId as accountIdC, userId as userIdC}

  def make[F[_]: Concurrent](pool: Resource[F, Session[F]]): Accounts[F] =
    new Accounts[F] {

      def listFor(user: UserId): F[List[Account]] =
        pool.use(_.prepare(Q.listForUser).flatMap(_.stream(user, 64).compile.toList))

      def upsert(a: Account): F[AccountId] =
        pool.use(_.prepare(Q.upsert).flatMap(_.unique(a)))
    }

  private object Q {

    val listForUser: Query[UserId, Account] =
      sql"""
        SELECT id, user_id, provider, external_id, kind, currency, balance_minor, updated_at
        FROM accounts WHERE user_id = $userIdC
        ORDER BY updated_at DESC
      """.query(accountC)

    val upsert: Query[Account, AccountId] =
      sql"""
        INSERT INTO accounts (id, user_id, provider, external_id, kind, currency, balance_minor, updated_at)
        VALUES ($accountC)
        ON CONFLICT (user_id, provider, external_id) DO UPDATE
          SET balance_minor = EXCLUDED.balance_minor,
              updated_at    = EXCLUDED.updated_at
        RETURNING id
      """.query(accountIdC)

  }

}
