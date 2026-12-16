package hmda.persistence

import io.r2dbc.spi.ConnectionFactory

import java.time.Instant
import java.util.concurrent.TimeUnit
import org.apache.pekko.actor
import org.apache.pekko.actor.testkit.typed.scaladsl.TestProbe
import org.apache.pekko.actor.typed.scaladsl.Behaviors
import org.apache.pekko.actor.typed.scaladsl.adapter._
import org.apache.pekko.actor.typed.{ ActorRef, ActorSystem, Behavior, TypedActorContext }
import org.apache.pekko.persistence.r2dbc.ConnectionFactoryProvider
import org.apache.pekko.persistence.typed.PersistenceId
import org.apache.pekko.persistence.typed.scaladsl.EventSourcedBehavior.CommandHandler
import org.apache.pekko.persistence.typed.scaladsl.{ Effect, EventSourcedBehavior }
import org.apache.pekko.stream.Materializer
import org.apache.pekko.stream.scaladsl.{ Sink, Source }
import org.scalacheck.Gen
import org.scalatest.concurrent.Waiters.PatienceConfig
import org.scalatest.{ BeforeAndAfterAll, WordSpec }
import org.testcontainers.containers.FixedHostPortGenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.postgresql.PostgreSQLContainer

import scala.concurrent.{ Await, ExecutionContext }
import scala.io.{ Source => IoSource }
import scala.util.Using
import scala.concurrent.duration._
import scala.jdk.CollectionConverters._

abstract class PekkoPersistenceSpec extends WordSpec with BeforeAndAfterAll {

  sealed trait Command
  sealed trait Event
  case class Request(replyTo: ActorRef[Event]) extends Command
  case object Response                         extends Event

  implicit val system: actor.ActorSystem
  implicit val typedSystem: ActorSystem[_]
  implicit val pkPatienceConfig: PatienceConfig = PatienceConfig(timeout = 30.seconds, interval = 3.seconds)

  private val sql = Using(IoSource.fromResource("pekko-r2dbc-test-schema.sql")) {
    _.mkString
      .split(";")
      .map(_.trim)
      .filter(s => s.nonEmpty && !s.startsWith("--"))
  }.get

//  private val testContainer = new FixedHostPortGenericContainer("postgres:17")
  private val testContainer = new PostgreSQLContainer("postgres:17")
    .withDatabaseName("postgres")
    .withUsername("postgres")
    .withPassword("postgres")

  override def beforeAll(): Unit = {
//    testContainer.withFixedExposedPort(5432, 5432)
//    testContainer.withEnv("POSTGRES_USER", "postgres")
//    testContainer.withEnv("POSTGRES_PASSWORD", "postgres")
//    testContainer.withEnv("POSTGRES_DB", "postgres")
    testContainer.withEnv("POSTGRES_HOST_AUTH_METHOD", "trust")
    testContainer.setPortBindings(List("5432:5432").asJava)
//    testContainer.waitingFor(
//      Wait.forLogMessage(".*database system is ready to accept connections.*\\n", 2)
//    )
    testContainer.start()
    awaitPersistenceInit()
    super.beforeAll()
  }

  override def afterAll(): Unit = {
    system.terminate()
    testContainer.stop()
    super.afterAll()
  }

  private def createSchema(connectionFactory: ConnectionFactory)(implicit ec: ExecutionContext, mat: Materializer) =
    Source.fromPublisher(connectionFactory.create())
      .flatMapConcat { conn =>
        Source(sql.toList)
          .flatMapConcat(stmt => Source.fromPublisher(conn.createStatement(stmt).execute()))
          .flatMapConcat(res => Source.fromPublisher(res.getRowsUpdated))
          .watchTermination() {
            (_, done) => done.andThen {
              case _ => conn.close()
            }
          }
      }
      .runWith(Sink.ignore)

  private def cleanupDb(connectionFactory: ConnectionFactory)(implicit ec: ExecutionContext, mat: Materializer) =
    Source.fromPublisher(connectionFactory.create())
      .flatMapConcat { conn =>
        Source.fromPublisher(conn.createStatement("truncate actor_persistence_test.event_journal").execute())
          .watchTermination() {
            (_, done) =>
              done.andThen {
                case _ => conn.close()
              }
          }
      }
      .runWith(Sink.ignore)

  def awaitPersistenceInit(): Unit = {
    val id    = Instant.now().toEpochMilli
    val probe = TestProbe[Event](s"probe-$id")
    val t0    = System.nanoTime()

    implicit val ec: ExecutionContext = typedSystem.executionContext
    implicit val mat: Materializer = Materializer(typedSystem)

    val connectionFactory = ConnectionFactoryProvider(typedSystem).connectionFactoryFor("pekko.persistence.r2dbc.connection-factory")

    Await.result(createSchema(connectionFactory), 10.seconds)
    Await.result(cleanupDb(connectionFactory), 10.seconds)

    probe.within(60.seconds) {
      probe.awaitAssert {
        val actor =
          system.spawn(AwaitPersistenceInit.behavior, actorName)
        actor ! Request(probe.ref)
        probe.expectMessage(90.seconds, Response)
        system.log.debug("awaitPersistenceInit took {} ms {}", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0), system.name)
      }
    }
  }

  object AwaitPersistenceInit {

    final val name = "AwaitPersistenceInit"

    case class AwaitState(nr: Int = 0)

    def behavior: Behavior[Command] =
      Behaviors.setup { ctx =>
        EventSourcedBehavior[Command, Event, AwaitState](
          persistenceId = PersistenceId.ofUniqueId("await-persistence-id"),
          emptyState = AwaitState(),
          commandHandler = commandHandler(ctx),
          eventHandler = eventHandler
        )
      }

    def commandHandler(ctx: TypedActorContext[Command]): CommandHandler[Command, Event, AwaitState] = { (_, cmd) =>
      val log = ctx.asScala.log
      cmd match {
        case Request(replyTo) =>
          Effect.persist(Response).thenRun { _ =>
            log.debug(s"Persisted: $cmd")
            replyTo ! Response
          }

      }
    }

    val eventHandler: (AwaitState, Event) => AwaitState = {
      case (state, Response) => state.copy(nr = state.nr + 1)
      case _                 => AwaitState()
    }

  }

  protected def actorName: String = {
    val now = Instant.now().toEpochMilli
    Gen.alphaStr.suchThat(s => s != "").sample.getOrElse(s"name-$now")
  }

}