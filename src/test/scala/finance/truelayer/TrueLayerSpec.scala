package finance.truelayer

import java.time.LocalDate

import cats.effect.*

import finance.config.TrueLayerConfig
import finance.domain.*
import finance.http.given
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.client.Client
import org.http4s.dsl.io.*
import org.http4s.headers.`Content-Type`
import org.http4s.implicits.*

/**
  * Reads the example answers from TrueLayer's API reference.
  */
final class TrueLayerSpec extends CatsEffectSuite {

  private val config = TrueLayerConfig("id", "secret", "http://auth", "http://api", "", "", "")
  private val token  = TrueLayer.AccessToken("token")
  private val user   = UserId.assume(Uuid.next())

  private def json(body: String): IO[Response[IO]] =
    Ok(body, `Content-Type`(MediaType.application.json))

  private val api: TrueLayer[IO] = TrueLayer.fromHttp[IO](
    Client.fromHttpApp(
      HttpRoutes
        .of[IO] {
          case GET -> Root / "data" / "v1" / "accounts" => json("""{"results":[{
            "update_timestamp":"2017-02-07T17:29:24.740802Z",
            "account_id":"f1234560abf9f57287637624def390871",
            "account_type":"TRANSACTION",
            "display_name":"Club Lloyds",
            "currency":"GBP",
            "account_number":{"iban":"GB35LOYD12345678901234","number":"12345678"},
            "provider":{"provider_id":"lloyds"}}]}""")
          case GET -> Root / "data" / "v1" / "accounts" / "none" / "balance" =>
            json("""{"results":[]}""")
          case GET -> Root / "data" / "v1" / "accounts" / _ / "balance" => json("""{"results":[{
            "currency":"GBP","available":2150.8,"current":1161.2,"overdraft":1000,
            "update_timestamp":"2017-02-07T17:33:30.001222Z"}]}""")
          case GET -> Root / "data" / "v1" / "accounts" / _ / "transactions" =>
            json("""{"results":[{
            "transaction_id":"03c333979b729315545816aaa365c33f",
            "normalised_provider_transaction_id":"txn-1234",
            "timestamp":"2018-03-06T00:00:00Z",
            "description":"GOOGLE PLAY STORE",
            "amount":-2.99,
            "currency":"GBP",
            "transaction_type":"DEBIT",
            "transaction_category":"PURCHASE",
            "transaction_classification":["Entertainment","Games"]}]}""")
        }
        .orNotFound
    ),
    config
  )

  test("an account and its balance become an Account, in pence") {
    for {
      accounts <- api.listAccounts(token)
      balance  <- api.balance(token, accounts.head.account_id)
      account   = TrueLayer.toDomainAccount(user, accounts.head, balance.get)
    } yield {
      assertEquals[Option[String], Option[String]](
        account.toOption.map(_.externalId.value),
        Some("f1234560abf9f57287637624def390871")
      )
      assertEquals(kindAndBalance(account), Some((AccountKind.Checking, 116120L)))
    }
  }

  test("an account without a balance has none") {
    api.balance(token, "none").map(balance => assert(balance.isEmpty))
  }

  test("a transaction gets the id that doesn't change, and its amount in pence") {
    val day     = LocalDate.parse("2018-03-06")
    val account = AccountId.assume(Uuid.next())
    api.listTransactions(token, "acc", day, day).map { raw =>
      val stored: List[(String, Long, LocalDate)] =
        raw
          .flatMap(TrueLayer.toDomainTransaction(account, Currency("GBP"), _).toOption)
          .map(t => (t.externalId.value, t.amount.value, t.occurredOn))
      assertEquals(stored, List(("txn-1234", -299L, day)))
    }
  }

  private def kindAndBalance(account: Either[String, Account]): Option[(AccountKind, Long)] =
    account.toOption.map(a => (a.kind, a.balance.value))

  private def convert(kind: String, currency: String, balance: TrueLayer.RawBalance) =
    kindAndBalance(
      TrueLayer.toDomainAccount(user, TrueLayer.RawAccount("a", kind, currency, "A"), balance)
    )

  test("business accounts are read, and the decimals follow the currency") {
    val yen = TrueLayer.RawBalance("JPY", BigDecimal(500))
    assertEquals(convert("BUSINESS_TRANSACTION", "JPY", yen), Some((AccountKind.Checking, 500L)))
    assertEquals(convert("BUSINESS_SAVINGS", "JPY", yen), Some((AccountKind.Savings, 500L)))
  }

  test("a balance in another currency, or too large to store, is refused") {
    val euros = TrueLayer.RawBalance("EUR", BigDecimal(1))
    val huge  = TrueLayer.RawBalance("GBP", BigDecimal("1e30"))
    assertEquals(convert("SAVINGS", "GBP", euros), None)
    assertEquals(convert("SAVINGS", "GBP", huge), None)
  }

}
