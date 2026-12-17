package ophan.google.indexing.observatory

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.events.ScheduledEvent
import com.gu.http.redirect.resolver.UrlResolver
import Credentials.fetchKeyFromParameterStore
import ophan.google.indexing.observatory.logging.Logging
import ophan.google.indexing.observatory.model.{AvailabilityRecord, Site, Sites}

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.duration.*
import scala.concurrent.{Await, ExecutionContext, Future}
import scala.util.{Failure, Success}

object SiteProcessor extends Logging {

  /** Downloads sitemaps and updates availability for all sites in parallel, isolating failures per site. */
  def processSites(
    sites: Set[Site],
    fetchSitemaps: Site => Future[SitemapDownload],
    updateAvailability: SitemapDownload => Future[Set[AvailabilityRecord]]
  )(using ExecutionContext): Future[Set[Either[Throwable, Set[AvailabilityRecord]]]] =
    Future.traverse(sites)(processSite(_, fetchSitemaps, updateAvailability))

  private def processSite(
    site: Site,
    fetchSitemaps: Site => Future[SitemapDownload],
    updateAvailability: SitemapDownload => Future[Set[AvailabilityRecord]]
  )(using ExecutionContext): Future[Either[Throwable, Set[AvailabilityRecord]]] = {
    println(s"Handling site ${site.url}")
    Future.delegate(fetchSitemaps(site)).transformWith {
      case Failure(e) =>
        logger.error(Map("site" -> site.url), s"Problem getting sitemaps for ${site.url}", e)
        Future.successful(Left(e))
      case Success(sitemapDownload) =>
        Future.delegate(updateAvailability(sitemapDownload)).transform {
          case Success(updatedAvailabilityRecords) =>
            println(s"Completed site ${site.url}")
            Success(Right(updatedAvailabilityRecords))
          case Failure(e) =>
            logger.error(Map("site" -> site.url), s"Problem updating availability for ${site.url}", e)
            Success(Left(e))
        }
    }
  }
}

object Lambda extends Logging {

  val sitemapDownloader = new SitemapDownloader()

  val googleSearchService: GoogleSearchService = {
    val apiKey = fetchKeyFromParameterStore("Google/VertexAISearch/ApiKeyNotEncrypted")
    new GoogleSearchService(apiKey, "ophan-reborn-2017", "global")
  }

  val dataStore = new DataStore()

  private val redirectResolver = new UrlResolver(RedirectFollower)
  val availabilityUpdaterService = new AvailabilityUpdaterService(redirectResolver, dataStore, googleSearchService)

  /*
   * Logic handler
   */
  def go(): Unit = {
    val eventual = SiteProcessor.processSites(
      Sites.All,
      sitemapDownloader.fetchSitemapEntriesFor,
      availabilityUpdaterService.availabilityFor
    )

    Await.result(eventual, 40.seconds)
    println("Everything complete")
  }

  /*
   * Lambda's entry point
   */
  def handler(lambdaInput: ScheduledEvent, context: Context): Unit = {
    go()
  }
}
