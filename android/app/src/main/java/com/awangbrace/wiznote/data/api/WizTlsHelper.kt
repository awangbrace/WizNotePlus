package com.awangbrace.wiznote.data.api

import android.annotation.SuppressLint
import java.io.ByteArrayInputStream
import java.net.URI
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

data class TlsBundle(
    val sslSocketFactory: SSLSocketFactory,
    val trustManager: X509TrustManager,
    val hostnameVerifier: HostnameVerifier
)

/**
 * TLS trust helper aligned with WizNotePlus private-server CA trust (`~/.wiznote/private-ca.pem`)
 * and optional host-scoped self-signed certificate acceptance for private IP deployments
 * such as https://120.26.116.164:9005.
 */
object WizTlsHelper {

    fun extractHost(serverUrl: String): String? = runCatching {
        URI(serverUrl.trim()).host
    }.getOrNull()

    fun buildTlsBundle(
        serverUrl: String,
        customCaPem: String?,
        trustSelfSignedForServer: Boolean
    ): TlsBundle {
        val allowedHost = extractHost(serverUrl)
        val systemTrustManager = defaultSystemTrustManager()

        val trustManager: X509TrustManager = when {
            trustSelfSignedForServer -> createPermissiveTrustManager()
            !customCaPem.isNullOrBlank() -> createCompositeTrustManager(
                systemTrustManager,
                createPemTrustManager(customCaPem)
            )
            else -> systemTrustManager
        }

        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
        }

        val hostnameVerifier = HostnameVerifier { hostname, session ->
            if ((trustSelfSignedForServer || !customCaPem.isNullOrBlank()) &&
                allowedHost != null &&
                hostname.equals(allowedHost, ignoreCase = true)
            ) {
                true
            } else {
                javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier()
                    .verify(hostname, session)
            }
        }

        return TlsBundle(
            sslSocketFactory = sslContext.socketFactory,
            trustManager = trustManager,
            hostnameVerifier = hostnameVerifier
        )
    }

    private fun defaultSystemTrustManager(): X509TrustManager {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private fun createPemTrustManager(pem: String): X509TrustManager {
        val cf = CertificateFactory.getInstance("X.509")
        val certs = cf.generateCertificates(ByteArrayInputStream(pem.toByteArray(Charsets.UTF_8)))
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            certs.forEachIndexed { index, cert ->
                setCertificateEntry("wiz-private-ca-$index", cert)
            }
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(keyStore)
        return tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private fun createCompositeTrustManager(
        primary: X509TrustManager,
        secondary: X509TrustManager
    ): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            try {
                primary.checkClientTrusted(chain, authType)
            } catch (_: Exception) {
                secondary.checkClientTrusted(chain, authType)
            }
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            try {
                primary.checkServerTrusted(chain, authType)
            } catch (_: Exception) {
                secondary.checkServerTrusted(chain, authType)
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> =
            primary.acceptedIssuers + secondary.acceptedIssuers
    }

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun createPermissiveTrustManager(): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
