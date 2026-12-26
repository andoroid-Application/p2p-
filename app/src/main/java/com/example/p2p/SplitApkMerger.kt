package com.example.p2p

import android.content.Context
import com.android.apksig.ApkSigner
import com.reandroid.apk.ApkBundle
import com.reandroid.apk.ApkModule
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.chunk.xml.ResXmlAttribute
import com.reandroid.arsc.chunk.xml.ResXmlElement
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Security
import java.security.cert.X509Certificate
import java.util.Date

/**
 * Merges split APK modules (base.apk + config splits) into a single standalone installable .apk
 * using REAndroid ARSCLib, sanitizes split-only manifest constraints, and re-signs it with a
 * device-local RSA-2048 certificate via apksig (v1 + v2 + v3).
 */
object SplitApkMerger {

    private const val MERGE_WORK_DIR = "apk_merge_work"
    private const val OUTPUT_CACHE_DIR = "apks_bundles"
    private const val SIGNER_KEYSTORE_FILE = "local_relay_signer.p12"
    private const val SIGNER_ALIAS = "p2p_relay_local"
    private const val PREFS_NAME = "p2p_signer_prefs"
    private const val KEY_KS_PASS = "ks_pass"

    private val SPLIT_MANIFEST_ATTRS = setOf(
        "isSplitRequired",
        "requiredSplitTypes",
        "splitTypes"
    )

    private val SPLIT_METADATA_NAMES = setOf(
        "com.android.vending.splits",
        "com.android.vending.splits.required",
        "com.android.vending.derived.apk.id",
        "com.android.stamp.source",
        "com.android.stamp.type",
        "com.android.dynamic.apk.fused.modules"
    )

    fun mergeAndSign(
        context: Context,
        token: String,
        parts: List<ApkPartEntry>,
        minSdkVersion: Int,
        onProgress: ((String) -> Unit)? = null
    ): Result<File> = runCatching {
        require(parts.isNotEmpty()) { "統合対象のAPKがありません" }

        val safeToken = token.replace(Regex("[^A-Za-z0-9_-]"), "").ifBlank { "merged" }
        val workDir = File(context.cacheDir, "$MERGE_WORK_DIR/$safeToken")
        val outDir = File(context.cacheDir, OUTPUT_CACHE_DIR)
        if (!outDir.exists()) outDir.mkdirs()

        val unsignedApk = File(workDir, "unsigned_merged.apk")
        val signedApk = File(outDir, "$safeToken.apk")

        try {
            if (workDir.exists()) workDir.deleteRecursively()
            workDir.mkdirs()

            onProgress?.invoke("分割APKを準備しています (${parts.size}個)…")
            val splitInputDir = File(workDir, "splits").apply { mkdirs() }
            for (part in parts) {
                val src = File(part.filePath)
                if (!src.exists() || !src.canRead()) continue
                var destName = P2pProtocol.sanitizeFileName(part.fileName)
                    .replace("/", "_")
                    .replace("\\", "_")
                if (!destName.endsWith(".apk", ignoreCase = true)) destName += ".apk"
                val dest = File(splitInputDir, destName)
                src.copyTo(dest, overwrite = true)
            }

            onProgress?.invoke("リソースとマニフェストを統合しています…")
            val bundle = ApkBundle()
            bundle.loadApkDirectory(splitInputDir)
            val mergedModule: ApkModule = bundle.mergeModules(true)

            sanitizeManifest(mergedModule.androidManifest)
            stripOldSignatures(mergedModule)

            onProgress?.invoke("単体APKを書き出しています…")
            mergedModule.writeApk(unsignedApk)
            mergedModule.close()
            bundle.close()

            onProgress?.invoke("APKに署名しています (v1/v2/v3)…")
            val (privateKey, cert) = loadOrCreateLocalSigner(context)
            signApkFile(
                inputApk = unsignedApk,
                outputApk = signedApk,
                privateKey = privateKey,
                certificate = cert,
                minSdkVersion = minSdkVersion
            )

            signedApk
        } catch (e: Exception) {
            if (signedApk.exists()) signedApk.delete()
            throw e
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    internal fun sanitizeManifest(manifest: AndroidManifestBlock?) {
        manifest ?: return
        val manifestElem = manifest.manifestElement ?: return

        removeNamedAttributes(manifestElem, SPLIT_MANIFEST_ATTRS + "split")

        val appElem = manifest.applicationElement
        if (appElem != null) {
            removeNamedAttributes(appElem, SPLIT_MANIFEST_ATTRS)
            // Keep extractNativeLibs compatible when multiple ABIs are packed into one APK
            val metaList = appElem.listElements("meta-data").toList()
            for (meta in metaList) {
                val nameAttr = meta.searchAttributeByResourceId(AndroidManifestBlock.ID_name)
                    ?: meta.searchAttributeByName("name")
                val metaName = nameAttr?.valueAsString
                if (metaName != null && (metaName in SPLIT_METADATA_NAMES || metaName.startsWith("com.android.vending.splits"))) {
                    appElem.remove(meta)
                }
            }
        }

        manifest.refresh()
    }

    private fun removeNamedAttributes(element: ResXmlElement, targetNames: Set<String>) {
        val attrsToRemove = mutableListOf<ResXmlAttribute>()
        val count = element.attributeCount
        for (i in 0 until count) {
            val attr = element.getAttributeAt(i) ?: continue
            val name = attr.name
            if (name != null && name in targetNames) {
                attrsToRemove.add(attr)
            }
        }
        for (attr in attrsToRemove) {
            element.removeAttribute(attr)
        }
    }

    private fun stripOldSignatures(module: ApkModule) {
        val zipMap = module.zipEntryMap
        val toRemove = mutableListOf<String>()
        val iterator = zipMap.iterator()
        while (iterator.hasNext()) {
            val inputSource = iterator.next()
            val alias = inputSource.alias ?: continue
            val upper = alias.uppercase()
            if (upper.startsWith("META-INF/") && (
                    upper.endsWith(".SF") ||
                        upper.endsWith(".RSA") ||
                        upper.endsWith(".DSA") ||
                        upper.endsWith(".EC") ||
                        upper == "META-INF/MANIFEST.MF"
                    )
            ) {
                toRemove.add(alias)
            }
        }
        for (name in toRemove) {
            zipMap.remove(name)
        }
    }

    fun signApkFile(
        inputApk: File,
        outputApk: File,
        privateKey: PrivateKey,
        certificate: X509Certificate,
        minSdkVersion: Int
    ) {
        val signerConfig = ApkSigner.SignerConfig.Builder(
            "CERT",
            privateKey,
            listOf(certificate)
        ).build()

        val signer = ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(inputApk)
            .setOutputApk(outputApk)
            .setMinSdkVersion(minSdkVersion.coerceIn(21, 37))
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .build()
        signer.sign()
    }

    internal fun generateSelfSignedKeyAndCert(): Pair<PrivateKey, X509Certificate> {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(BouncyCastleProvider())
        }
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, SecureRandom())
        val keyPair = kpg.generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 60 * 60 * 1000)
        val notAfter = Date(now + 20L * 365 * 24 * 60 * 60 * 1000)
        val serial = BigInteger(64, SecureRandom()).abs().max(BigInteger.ONE)
        val subject = X500Name("CN=P2PShare Local Merge, O=Local Device")

        val certBuilder = JcaX509v3CertificateBuilder(
            subject,
            serial,
            notBefore,
            notAfter,
            subject,
            keyPair.public
        )
        val contentSigner = JcaContentSignerBuilder("SHA256withRSA")
            .build(keyPair.private)
        val certHolder = certBuilder.build(contentSigner)
        val cert = JcaX509CertificateConverter().getCertificate(certHolder)
        return keyPair.private to cert
    }

    private fun loadOrCreateLocalSigner(context: Context): Pair<PrivateKey, X509Certificate> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val ksFile = File(context.filesDir, SIGNER_KEYSTORE_FILE)
        var passStr = prefs.getString(KEY_KS_PASS, null)

        if (ksFile.exists() && !passStr.isNullOrBlank()) {
            val loaded = runCatching {
                val pass = passStr.toCharArray()
                val ks = KeyStore.getInstance("PKCS12")
                FileInputStream(ksFile).use { ks.load(it, pass) }
                val key = ks.getKey(SIGNER_ALIAS, pass) as PrivateKey
                val cert = ks.getCertificate(SIGNER_ALIAS) as X509Certificate
                key to cert
            }.getOrNull()
            if (loaded != null) return loaded
        }

        val (privateKey, cert) = generateSelfSignedKeyAndCert()
        val newPassBytes = ByteArray(24)
        SecureRandom().nextBytes(newPassBytes)
        passStr = newPassBytes.joinToString("") { "%02x".format(it) }
        val pass = passStr.toCharArray()

        val ks = KeyStore.getInstance("PKCS12")
        ks.load(null, pass)
        ks.setKeyEntry(SIGNER_ALIAS, privateKey, pass, arrayOf(cert))
        FileOutputStream(ksFile).use { ks.store(it, pass) }
        prefs.edit().putString(KEY_KS_PASS, passStr).apply()
        return privateKey to cert
    }
}
