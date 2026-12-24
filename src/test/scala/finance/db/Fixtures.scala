package finance.db

import java.time.{Instant, LocalDate}

import cats.effect.*

import finance.domain.*
import munit.Assertions.fail

object Fixtures {

  val email: Email       = Email("ada@example.com")
  val name: DisplayName  = DisplayName("Ada")
  val hash: PasswordHash = PasswordHash("not a real hash")

  def newUser(users: Users[IO], email: Email): IO[UserId] =
    users.register(email, name, hash).map(_.fold(fail(s"${email.value} is taken"))(_.id))

  def account(user: UserId, externalId: ExternalId, balance: Long): Account = Account(
    id = AccountId.assume(Uuid.next()),
    userId = user,
    provider = "truelayer",
    externalId = externalId,
    kind = AccountKind.Checking,
    currency = Currency("GBP"),
    balance = BalanceMinor.assume(balance),
    updatedAt = Instant.parse("2026-01-01T00:00:00Z")
  )

  def transaction(
      account: AccountId,
      externalId: String,
      on: String,
      amount: Long,
      category: Option[CategoryLabel],
      merchant: Merchant = Merchant("Shop")
  ): Transaction = Transaction(
    id = TransactionId.assume(Uuid.next()),
    accountId = account,
    externalId = ExternalId.either(externalId).fold(fail(_), identity),
    occurredOn = LocalDate.parse(on),
    amount = AmountMinor.assume(amount),
    currency = Currency("GBP"),
    merchant = merchant,
    category = category
  )

}
