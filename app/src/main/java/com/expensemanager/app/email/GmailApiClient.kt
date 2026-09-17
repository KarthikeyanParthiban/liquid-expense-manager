package com.expensemanager.app.email

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class GmailMessageSummary(
    val id: String,
    val threadId: String
)

data class GmailSearchResponse(
    val messages: List<GmailMessageSummary>,
    val nextPageToken: String?,
    val resultSizeEstimate: Int
)

data class GmailMessageDetail(
    val id: String,
    val internalDate: Long,
    val from: String,
    val subject: String,
    val snippet: String,
    val bodyText: String
)

class GmailApiClient {

    companion object {
        private const val BASE_URL = "https://gmail.googleapis.com/gmail/v1/users/me"
    }

    suspend fun searchMessages(
        accessToken: String,
        query: String,
        maxResults: Int = 50,
        pageToken: String? = null
    ): Result<GmailSearchResponse> = withContext(Dispatchers.IO) {
        return@withContext try {
            val encodedQuery = URLEncoder.encode(query, "UTF-8")
            val urlBuilder = StringBuilder("$BASE_URL/messages?q=$encodedQuery&maxResults=$maxResults")
            if (!pageToken.isNullOrBlank()) {
                urlBuilder.append("&pageToken=").append(URLEncoder.encode(pageToken, "UTF-8"))
            }

            val connection = (URL(urlBuilder.toString()).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer $accessToken")
                setRequestProperty("Accept", "application/json")
                connectTimeout = 15000
                readTimeout = 15000
            }

            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                val errorStream = connection.errorStream
                val errorMsg = errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $responseCode"
                return@withContext Result.failure(Exception("Gmail API Error ($responseCode): $errorMsg"))
            }

            val responseBody = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(responseBody)

            val messagesList = mutableListOf<GmailMessageSummary>()
            if (json.has("messages")) {
                val array = json.getJSONArray("messages")
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    messagesList.add(
                        GmailMessageSummary(
                            id = obj.optString("id", ""),
                            threadId = obj.optString("threadId", "")
                        )
                    )
                }
            }

            val nextToken = if (json.has("nextPageToken")) json.getString("nextPageToken") else null
            val estimate = json.optInt("resultSizeEstimate", messagesList.size)

            Result.success(
                GmailSearchResponse(
                    messages = messagesList,
                    nextPageToken = nextToken,
                    resultSizeEstimate = estimate
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetchMessage(
        accessToken: String,
        messageId: String
    ): Result<GmailMessageDetail> = withContext(Dispatchers.IO) {
        return@withContext try {
            val url = URL("$BASE_URL/messages/$messageId?format=full")
            val connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer $accessToken")
                setRequestProperty("Accept", "application/json")
                connectTimeout = 15000
                readTimeout = 15000
            }

            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                val errorMsg = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $responseCode"
                return@withContext Result.failure(Exception("Gmail API Fetch Error ($responseCode): $errorMsg"))
            }

            val responseBody = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(responseBody)

            val id = json.optString("id", messageId)
            val internalDate = json.optLong("internalDate", System.currentTimeMillis())
            val snippet = json.optString("snippet", "")

            var from = ""
            var subject = ""

            val payload = json.optJSONObject("payload")
            if (payload != null) {
                val headers = payload.optJSONArray("headers")
                if (headers != null) {
                    for (i in 0 until headers.length()) {
                        val header = headers.getJSONObject(i)
                        val name = header.optString("name", "")
                        val value = header.optString("value", "")
                        if (name.equals("From", ignoreCase = true)) {
                            from = value
                        } else if (name.equals("Subject", ignoreCase = true)) {
                            subject = value
                        }
                    }
                }
            }

            val bodyText = extractBodyText(payload) ?: snippet

            Result.success(
                GmailMessageDetail(
                    id = id,
                    internalDate = internalDate,
                    from = from,
                    subject = subject,
                    snippet = snippet,
                    bodyText = bodyText
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun extractBodyText(payload: JSONObject?): String? {
        if (payload == null) return null

        // 1. Direct body data
        val directBody = payload.optJSONObject("body")
        val directData = directBody?.optString("data", "")
        if (!directData.isNullOrBlank()) {
            val decoded = decodeBase64Safe(directData)
            if (!decoded.isNullOrBlank()) {
                val mimeType = payload.optString("mimeType", "")
                return if (mimeType.contains("html", ignoreCase = true)) stripHtml(decoded) else decoded
            }
        }

        // 2. Search parts
        val parts = payload.optJSONArray("parts")
        if (parts != null) {
            return extractFromParts(parts)
        }

        return null
    }

    private fun extractFromParts(parts: JSONArray): String? {
        var plainTextCandidate: String? = null
        var htmlCandidate: String? = null

        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            val mimeType = part.optString("mimeType", "")
            val bodyObj = part.optJSONObject("body")
            val data = bodyObj?.optString("data", "")

            if (!data.isNullOrBlank()) {
                val decoded = decodeBase64Safe(data)
                if (!decoded.isNullOrBlank()) {
                    if (mimeType.equals("text/plain", ignoreCase = true)) {
                        plainTextCandidate = decoded
                        break // plain text is preferred
                    } else if (mimeType.equals("text/html", ignoreCase = true) && htmlCandidate == null) {
                        htmlCandidate = stripHtml(decoded)
                    }
                }
            }

            // Nested multipart recursion
            if (part.has("parts")) {
                val nestedParts = part.getJSONArray("parts")
                val nestedResult = extractFromParts(nestedParts)
                if (!nestedResult.isNullOrBlank()) {
                    return nestedResult
                }
            }
        }

        return plainTextCandidate ?: htmlCandidate
    }

    private fun decodeBase64Safe(base64UrlStr: String): String? {
        return try {
            val decodedBytes = Base64.decode(base64UrlStr, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
            String(decodedBytes, Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    private fun stripHtml(html: String): String {
        return html
            .replace(Regex("(?i)<style[^>]*>.*?</style>", RegexOption.DOT_MATCHES_ALL), " ")
            .replace(Regex("(?i)<script[^>]*>.*?</script>", RegexOption.DOT_MATCHES_ALL), " ")
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</p>"), "\n")
            .replace(Regex("(?i)</td>"), " ")
            .replace(Regex("(?i)</tr>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
