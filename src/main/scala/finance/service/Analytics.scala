package finance.service

import java.time.{YearMonth, ZoneOffset}

import cats.effect.*
import cats.syntax.all.*

import finance.db.Transactions
import finance.domain.*

trait Analytics[F[_]] {

  def monthly(user: UserId, month: YearMonth): F[MonthlySummary]

  /**
    * This month and the ones before it, `n` in all, newest first.
    */
  def lastNMonths(user: UserId, n: Int): F[List[MonthlySummary]]

}

object Analytics {

  def make[F[_]: Temporal](txs: Transactions[F]): Analytics[F] =
    new Analytics[F] {

      def monthly(user: UserId, month: YearMonth): F[MonthlySummary] =
        txs.monthlyTotals(user, month, month).map(summary(month, _))

      def lastNMonths(user: UserId, n: Int): F[List[MonthlySummary]] =
        Clock[F].realTimeInstant.flatMap { now =>
          // UTC, like the dates of the transactions.
          val current = YearMonth.from(now.atZone(ZoneOffset.UTC))
          val months  = List.tabulate(n)(i => current.minusMonths(i.toLong))
          months.lastOption.fold(List.empty[MonthlySummary].pure[F]) { oldest =>
            txs.monthlyTotals(user, oldest, current).map { totals =>
              val byMonth = totals.groupBy(_.month)
              months.map(month => summary(month, byMonth.getOrElse(month, Nil)))
            }
          }
        }
    }

  private def summary(month: YearMonth, totals: List[MonthlyCategoryTotal]): MonthlySummary = {
    val inflow  = totals.map(_.inflowMinor).sum
    val outflow = totals.map(_.outflowMinor).sum

    MonthlySummary(
      month = month,
      inflowMinor = inflow,
      outflowMinor = outflow,
      netMinor = inflow - outflow,
      byCategory = totals
        .flatMap(t => t.category.map(CategoryTotal(_, t.inflowMinor - t.outflowMinor, t.count)))
        .sortBy(-_.totalMinor.abs)
    )
  }

}
