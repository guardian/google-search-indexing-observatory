package ophan.google.indexing.observatory

import ophan.google.indexing.observatory.logging.Logging
import ophan.google.indexing.observatory.model.Site

import java.io.ByteArrayInputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpClient.Redirect
import java.net.http.HttpClient.Version.HTTP_2
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodyHandlers
import java.time.Duration.ofSeconds
import java.time.{Duration, Instant}
import scala.concurrent.{ExecutionContext, Future}
import scala.jdk.FutureConverters.*
import scala.util.{Failure, Success}


case class SitemapDownload(site: Site, timestamp: Instant, allUris: Set[URI])

class SitemapDownloader(implicit
 ec: ExecutionContext
) extends Logging {
  val client: HttpClient = HttpClient.newBuilder.version(HTTP_2).followRedirects(Redirect.NORMAL)
    .connectTimeout(ofSeconds(20)).build

  def fetchSitemapEntriesFor(site: Site): Future[SitemapDownload] = {
    val start = Instant.now()
    Future.traverse(site.sitemaps) { sitemapUrl =>
      Future.delegate(fetchSitemap(site, sitemapUrl)).transform(result => Success(sitemapUrl -> result))
    }.flatMap { results =>
      val failures = results.collect { case (sitemapUrl, Failure(e)) =>
        logger.error(Map("site" -> site.url, "sitemap.url" -> sitemapUrl), s"Problem getting $sitemapUrl sitemap", e)
        e
      }
      val successes = results.collect { case (_, Success(uris)) => uris }
      if (successes.isEmpty && failures.nonEmpty) {
        Future.failed(failures.head)
      } else {
        Future.successful(SitemapDownload(site, start, successes.flatten))
      }
    }
  }

  protected def fetchSitemap(site: Site, sitemapUrl: URI): Future[Set[URI]] =
    client.sendAsync(HttpRequest.newBuilder(sitemapUrl).GET().timeout(Duration.ofSeconds(30)).build(), BodyHandlers.ofString()).asScala.map { response =>
      logger.info(Map(
        "site" -> site.url,
        "sitemap.url" -> sitemapUrl,
        "sitemap.response.statusCode" -> response.statusCode()
      ), s"Received HTTP ${response.statusCode()} response for $sitemapUrl sitemap")
      val uris: Set[URI] = SitemapParser.parse(new ByteArrayInputStream(response.body.getBytes()), site.url)
      logger.info(Map(
        "site" -> site.url,
        "sitemap.url" -> sitemapUrl,
        "sitemap.uris.size" -> uris.size
      ), s"Found ${uris.size} uris in $sitemapUrl sitemap")
      uris
    }
}
