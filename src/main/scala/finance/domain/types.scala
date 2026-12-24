package finance.domain

import java.time.{Instant, LocalDate}
import java.util.UUID

import io.github.iltotore.iron.*
import io.github.iltotore.iron.constraint.all.*

// ---------- Identifiers (opaque newtypes over UUID/Long) ----------

type UserId = UserId.T
object UserId extends RefinedType[UUID, Pure] {
  given CanEqual[T, T] = CanEqual.derived
}

type AccountId = AccountId.T
object AccountId extends RefinedType[UUID, Pure] {}

type TransactionId = TransactionId.T
object TransactionId extends RefinedType[UUID, Pure] {}

type CategoryId = CategoryId.T
object CategoryId extends RefinedType[Int, Positive] {}

// ---------- Validated value objects ----------

/**
  * RFC-5322-ish email check (simple but adequate for sign-up).
  */
type EmailConstraint = Not[Blank] & Match["""^[^@\s]+@[^@\s]+\.[^@\s]+$"""]
type Email           = Email.T
object Email extends RefinedType[String, EmailConstraint] {}

/**
  * Display name: 1..120 non-blank chars.
  */
type DisplayName = DisplayName.T
object DisplayName extends RefinedType[String, Not[Blank] & MaxLength[120]] {}

/**
  * ISO-4217 currency code (3 uppercase letters).
  */
type Currency = Currency.T
object Currency extends RefinedType[String, FixedLength[3] & Match["^[A-Z]{3}$"]] {}

/**
  * Money stored in minor units (e.g. cents). Negative values represent outflows. No further
  * constraint — the sign carries meaning.
  */
type AmountMinor = AmountMinor.T
object AmountMinor extends RefinedType[Long, Pure] {}

/**
  * Account balance in minor units — may legitimately be negative (overdraft).
  */
type BalanceMinor = BalanceMinor.T
object BalanceMinor extends RefinedType[Long, Pure] {}

/**
  * Free-text merchant/description, trimmed to a reasonable length.
  */
type Merchant = Merchant.T
object Merchant extends RefinedType[String, Not[Blank] & MaxLength[200]] {}

/**
  * Category label used when the ML engine assigns a class.
  */
type CategoryLabel = CategoryLabel.T
object CategoryLabel extends RefinedType[String, Not[Blank] & MaxLength[64]] {
  given CanEqual[T, T] = CanEqual.derived
}

/**
  * Bcrypt hash string. The constraint is intentionally loose because hash formats vary; we just
  * want a non-blank, bounded String so a malformed row can't sneak past the DB boundary.
  */
type PasswordHash = PasswordHash.T
object PasswordHash extends RefinedType[String, Not[Blank] & MaxLength[120]] {}

/**
  * Plaintext password coming in over the wire. 8..200 chars; everything else is the hashing
  * function's problem.
  */
type PlainPassword = PlainPassword.T
object PlainPassword extends RefinedType[String, MinLength[8] & MaxLength[200]] {}

/**
  * An id given by the bank or by TrueLayer. The limit is the length of the `external_id` columns.
  */
type ExternalId = ExternalId.T
object ExternalId extends RefinedType[String, Not[Blank] & MaxLength[128]] {}

// ---------- Aggregates ----------

final case class User(
    id: UserId,
    email: Email,
    displayName: DisplayName,
    createdAt: Instant
)

/**
  * `value` is the name used in the database and in JSON.
  */
enum AccountKind(val value: String) derives CanEqual {

  case Checking extends AccountKind("checking")
  case Savings  extends AccountKind("savings")
  case Credit   extends AccountKind("credit")

}

object AccountKind {

  def either(value: String): Either[String, AccountKind] =
    values.find(_.value == value).toRight(s"unknown account kind: $value")

}

final case class Account(
    id: AccountId,
    userId: UserId,
    provider: String,       // e.g. "truelayer"
    externalId: ExternalId, // bank-side id
    kind: AccountKind,
    currency: Currency,
    balance: BalanceMinor,
    updatedAt: Instant
)

final case class Transaction(
    id: TransactionId,
    accountId: AccountId,
    externalId: ExternalId, // the same for the same transaction in every sync
    occurredOn: LocalDate,
    amount: AmountMinor,
    currency: Currency,
    merchant: Merchant,
    category: Option[CategoryLabel]
)

// ---------- Domain summaries returned by analytics ----------

/**
  * One user's transactions in one month and category, added up by the database. `outflowMinor` is
  * positive.
  */
final case class MonthlyCategoryTotal(
    month: java.time.YearMonth,
    category: Option[CategoryLabel],
    inflowMinor: Long,
    outflowMinor: Long,
    count: Int
)

final case class CategoryTotal(category: CategoryLabel, totalMinor: Long, count: Int)

final case class MonthlySummary(
    month: java.time.YearMonth,
    inflowMinor: Long,
    outflowMinor: Long,
    netMinor: Long,
    byCategory: List[CategoryTotal]
)

final case class Insight(
    title: DisplayName,
    body: String,
    estimatedSavingMinor: Option[Long]
)
