package finance.db

import java.time.{LocalDate, ZoneOffset}
import java.util.UUID

import scala.util.Try

import finance.domain.*
import skunk.*
import skunk.codec.all.*
import skunk.data.{Arr, Type}
import io.github.iltotore.iron.constraint.all.*
import io.github.iltotore.iron.skunk.*

/**
  * Skunk codecs for the domain.
  *
  * `iron-skunk` adds an extension `codec.refined[C]: Codec[A :| C]` that decodes via the base codec
  * and then runs the Iron constraint at the boundary. `_.value` (provided by RefinedType) unwraps
  * the opaque type back to its IronType, and `assume` rewraps a known-good value without
  * re-validating.
  */
object Codecs {

  // --- scalars ---

  val email: Codec[Email] =
    varchar(254).refined[EmailConstraint].imap(Email.assume)(_.value)

  val displayName: Codec[DisplayName] =
    varchar(120).refined[Not[Blank] & MaxLength[120]].imap(DisplayName.assume)(_.value)

  val currency: Codec[Currency] =
    bpchar(3).refined[FixedLength[3] & Match["^[A-Z]{3}$"]].imap(Currency.assume)(_.value)

  val merchant: Codec[Merchant] =
    varchar(200).refined[Not[Blank] & MaxLength[200]].imap(Merchant.assume)(_.value)

  val passwordHash: Codec[PasswordHash] =
    varchar(120).refined[Not[Blank] & MaxLength[120]].imap(PasswordHash.assume)(_.value)

  val category: Codec[CategoryLabel] =
    varchar(64).refined[Not[Blank] & MaxLength[64]].imap(CategoryLabel.assume)(_.value)

  val amountMinor: Codec[AmountMinor] =
    int8.imap(AmountMinor.assume)(_.value)

  val balanceMinor: Codec[BalanceMinor] =
    int8.imap(BalanceMinor.assume)(_.value)

  val userId: Codec[UserId]               = uuid.imap(UserId.assume)(_.value)
  val accountId: Codec[AccountId]         = uuid.imap(AccountId.assume)(_.value)
  val transactionId: Codec[TransactionId] = uuid.imap(TransactionId.assume)(_.value)

  val externalId: Codec[ExternalId] =
    varchar(128).refined[Not[Blank] & MaxLength[128]].imap(ExternalId.assume)(_.value)

  val accountKind: Codec[AccountKind] =
    varchar(16).eimap(AccountKind.either)(_.value)

  val instant: Codec[java.time.Instant] =
    timestamptz.imap(_.toInstant)(_.atOffset(ZoneOffset.UTC))

  // --- arrays, for inserting many rows with `unnest` (skunk has none for uuid and date) ---

  val uuidArray: Codec[Arr[UUID]] =
    Codec.array(_.toString, parsed(UUID.fromString), Type._uuid)

  val dateArray: Codec[Arr[LocalDate]] =
    Codec.array(_.toString, parsed(LocalDate.parse(_)), Type._date)

  private def parsed[A](parse: String => A)(text: String): Either[String, A] =
    Try(parse(text)).toEither.left.map(_.toString)

  // --- aggregates ---

  val user: Codec[User] =
    (userId *: email *: displayName *: instant).to[User]

  val account: Codec[Account] =
    (accountId *: userId *: varchar(64) *: externalId *: accountKind *: currency *:
      balanceMinor *: instant).to[Account]

}
