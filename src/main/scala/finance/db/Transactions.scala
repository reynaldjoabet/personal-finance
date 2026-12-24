package finance.db

import java.time.{LocalDate, YearMonth}

import cats.effect.*
import cats.syntax.all.*

import finance.domain.*
import skunk.{Transaction as _, *}
import skunk.codec.all.*
import skunk.data.{Arr, Completion}
import skunk.implicits.*

trait Transactions[F[_]] {

  /**
    * Store the transactions that aren't stored yet, and return how many were new.
    */
  def insertAll(txs: List[Transaction]): F[Int]

  /**
    * The user's totals per month and category, from the first to the last month, both included.
    * Months without transactions have no row.
    */
  def monthlyTotals(
      user: UserId,
      first: YearMonth,
      last: YearMonth
  ): F[List[MonthlyCategoryTotal]]

}

object Transactions {

  import Codecs.{category, dateArray, userId as userIdC, uuidArray}

  def make[F[_]: Concurrent](pool: Resource[F, Session[F]]): Transactions[F] =
    new Transactions[F] {

      def insertAll(txs: List[Transaction]): F[Int] =
        if (txs.isEmpty) 0.pure[F]
        else
          pool.use { session =>
            session.transaction.surround {
              for {
                _     <- session.prepare(Q.claimLegacy).flatMap(_.execute(txs))
                done  <- session.prepare(Q.insertAll).flatMap(_.execute(txs))
                count <- done match {
                           case Completion.Insert(count) => count.pure[F]
                           case other                    =>
                             Concurrent[F].raiseError[Int](
                               IllegalStateException(s"unexpected completion: $other")
                             )
                         }
              } yield count
            }
          }

      def monthlyTotals(
          user: UserId,
          first: YearMonth,
          last: YearMonth
      ): F[List[MonthlyCategoryTotal]] =
        pool.use(
          _.prepare(Q.monthlyTotals)
            .flatMap(_.stream((user, first.atDay(1), last.atEndOfMonth), 256).compile.toList)
        )
    }

  private object Q {

    // One array per column: a single statement, whatever the number of rows. The arrays can't hold
    // NULL, so a missing category travels as '', which no CategoryLabel can be.
    private val columns: Encoder[List[Transaction]] =
      (uuidArray *: uuidArray *: _varchar *: dateArray *: _int8 *: _varchar *: _varchar *: _varchar)
        .contramap { txs =>
          def column[A](value: Transaction => A): Arr[A] = Arr.fromFoldable(txs.map(value))
          (
            column(_.id.value),
            column(_.accountId.value),
            column(_.externalId.value),
            column(_.occurredOn),
            column(_.amount.value),
            column(_.currency.value),
            column(_.merchant.value),
            column(_.category.fold("")(_.value))
          )
        }

    // Rows from before the V2 migration have a placeholder instead of the bank's id. When the bank
    // sends such a transaction again, its row gets the real id, or insertAll would store it twice.
    // `n` pairs equal transactions one to one: two coffees on one day are two rows.
    // Can be removed 90 days (the sync window) after V3 has run.
    val claimLegacy: Command[List[Transaction]] =
      sql"""
        WITH incoming AS (
          SELECT account_id, external_id, occurred_on, amount_minor, merchant,
                 row_number() OVER (PARTITION BY account_id, occurred_on, amount_minor, merchant
                                    ORDER BY external_id) AS n
          FROM (
            SELECT DISTINCT ON (account_id, external_id) *
            FROM unnest($columns)
              AS u (id, account_id, external_id, occurred_on, amount_minor, currency, merchant, category)
            ORDER BY account_id, external_id
          ) AS r
          WHERE NOT EXISTS (
            SELECT 1 FROM transactions s
            WHERE s.account_id = r.account_id AND s.external_id = r.external_id
          )
        ), legacy AS (
          SELECT id, account_id, occurred_on, amount_minor, merchant,
                 row_number() OVER (PARTITION BY account_id, occurred_on, amount_minor, merchant
                                    ORDER BY id) AS n
          FROM transactions
          WHERE external_id LIKE 'legacy:%' AND account_id IN (SELECT account_id FROM incoming)
        )
        UPDATE transactions t
        SET external_id = incoming.external_id
        FROM legacy
        JOIN incoming USING (account_id, occurred_on, amount_minor, merchant, n)
        WHERE t.id = legacy.id AND t.external_id LIKE 'legacy:%'
      """.command

    val insertAll: Command[List[Transaction]] =
      sql"""
        INSERT INTO transactions
          (id, account_id, external_id, occurred_on, amount_minor, currency, merchant, category)
        SELECT id, account_id, external_id, occurred_on, amount_minor, currency, merchant, NULLIF(category, '')
        FROM unnest($columns)
          AS t (id, account_id, external_id, occurred_on, amount_minor, currency, merchant, category)
        ON CONFLICT (account_id, external_id) DO NOTHING
      """.command

    val monthlyTotals: Query[(UserId, LocalDate, LocalDate), MonthlyCategoryTotal] =
      sql"""
        SELECT date_trunc('month', t.occurred_on::timestamp)::date AS month,
               t.category,
               COALESCE(sum(t.amount_minor) FILTER (WHERE t.amount_minor > 0), 0)::bigint,
               COALESCE(-sum(t.amount_minor) FILTER (WHERE t.amount_minor < 0), 0)::bigint,
               count(*)::int
        FROM transactions t
        JOIN accounts a ON a.id = t.account_id
        WHERE a.user_id = $userIdC AND t.occurred_on BETWEEN $date AND $date
        GROUP BY month, t.category
        ORDER BY month, t.category
      """.query(
        (date.imap(YearMonth.from(_))(_.atDay(1)) *: category.opt *: int8 *: int8 *: int4)
          .to[MonthlyCategoryTotal]
      )

  }

}
