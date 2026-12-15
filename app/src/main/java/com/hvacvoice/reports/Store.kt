package com.hvacvoice.reports

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One editable bill line. [fromRates] marks prices filled from My Rates. */
data class LineItem(
    var name: String,
    var price: Double,
    var fromRates: Boolean = false
)

/** A saved job. Status is DRAFT, SENT or PAID. */
data class Job(
    var id: Long,
    var createdAt: Long,
    var customer: String,
    var problem: String,
    var workSummary: String,
    var reportNotes: String,
    var paymentTerms: String,
    var transcript: String,
    var items: MutableList<LineItem>,
    var taxRatePercent: Double,
    var status: String = STATUS_DRAFT,
    var documentsCreated: Boolean = false,
    var estimatePath: String = "",
    var invoicePath: String = "",
    var reportPath: String = "",
    /** Sample job: never counts against free documents, never duplicated. */
    var isSample: Boolean = false
) {
    fun subtotal(): Double = items.sumOf { it.price }
    fun taxAmount(): Double = subtotal() * taxRatePercent / 100.0
    fun total(): Double = subtotal() + taxAmount()
    fun title(): String {
        val who = if (customer.isBlank()) "New job" else customer
        val what = when {
            problem.contains("cool", true) -> "AC repair"
            problem.contains("heat", true) || problem.contains("furnace", true) -> "Heating repair"
            items.any { it.name.contains("Tune-up", true) } -> "Tune-up"
            else -> "HVAC service"
        }
        return "$who — $what"
    }

    companion object {
        const val STATUS_DRAFT = "DRAFT"
        const val STATUS_READY = "READY"
        const val STATUS_SENT = "SENT"
        const val STATUS_PAID = "PAID"
    }
}

data class BusinessSettings(
    var businessName: String = "Your HVAC Company",
    var phone: String = "",
    var email: String = "",
    var address: String = "",
    var defaultTaxRatePercent: Double = 0.0,
    var paymentDetails: String = "Cash, check, Zelle or Venmo",
    var paymentTerms: String = "Due on completion",
    /** Content URI of the business logo image, "" when none chosen. */
    var logoUri: String = "",
    /** Dark mode choice. Default light. PDFs always stay light. */
    var darkMode: Boolean = false
)

/**
 * Everything is stored on the phone only (SharedPreferences + JSON).
 * No account, no backend. Jobs, rates, settings and the free-document
 * counter all survive an app restart.
 */
class Store(context: Context) {

    private val prefs = context.getSharedPreferences("hvac_voice_store", Context.MODE_PRIVATE)

    var jobs: MutableList<Job> = mutableListOf()
    var rates: LinkedHashMap<String, Double> = defaultRates()
    /** Names of rate items the user added themselves (deletable). */
    var customRateNames: MutableSet<String> = mutableSetOf()
    var settings: BusinessSettings = BusinessSettings()

    /** Completed document sets created in [counterMonth] (yyyy-MM). */
    var counterMonth: String = currentMonth()
    var counterCount: Int = 0

    /** Test-build unlock so the tester is never blocked. No real billing yet. */
    var testUnlocked: Boolean = false

    init {
        load()
    }

    fun freeRemaining(): Int {
        rollCounterIfNeeded()
        return maxOf(0, FREE_PER_MONTH - counterCount)
    }

    fun canCreateDocuments(): Boolean = testUnlocked || freeRemaining() > 0

    /** Counts ONE completed document set. Empty/deleted drafts never count. */
    fun countDocumentSet() {
        rollCounterIfNeeded()
        counterCount += 1
        save()
    }

    private fun rollCounterIfNeeded() {
        val now = currentMonth()
        if (counterMonth != now) {
            counterMonth = now
            counterCount = 0
        }
    }

    fun clients(): List<String> =
        jobs.map { it.customer.trim() }.filter { it.isNotEmpty() }
            .distinct().sortedBy { it.lowercase(Locale.US) }

    fun save() {
        val root = JSONObject()
        root.put("jobs", JSONArray().apply { jobs.forEach { put(jobToJson(it)) } })
        root.put("rates", JSONObject().apply {
            for ((name, price) in rates) put(name, price)
        })
        root.put("settings", JSONObject().apply {
            put("businessName", settings.businessName)
            put("phone", settings.phone)
            put("email", settings.email)
            put("address", settings.address)
            put("defaultTaxRatePercent", settings.defaultTaxRatePercent)
            put("paymentDetails", settings.paymentDetails)
            put("paymentTerms", settings.paymentTerms)
            put("logoUri", settings.logoUri)
            put("darkMode", settings.darkMode)
        })
        root.put("customRateNames", JSONArray(customRateNames.toList()))
        root.put("counterMonth", counterMonth)
        root.put("counterCount", counterCount)
        root.put("testUnlocked", testUnlocked)
        prefs.edit().putString(KEY_DATA, root.toString()).apply()
    }

    private fun load() {
        val raw = prefs.getString(KEY_DATA, null) ?: return
        try {
            val root = JSONObject(raw)
            val jobsArray = root.optJSONArray("jobs") ?: JSONArray()
            for (i in 0 until jobsArray.length()) {
                jobs.add(jobFromJson(jobsArray.getJSONObject(i)))
            }
            val ratesObject = root.optJSONObject("rates")
            if (ratesObject != null) {
                val loaded = LinkedHashMap<String, Double>()
                val keys = ratesObject.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    loaded[key] = ratesObject.optDouble(key, 0.0)
                }
                if (loaded.isNotEmpty()) rates = loaded
            }
            val s = root.optJSONObject("settings")
            if (s != null) {
                settings = BusinessSettings(
                    businessName = s.optString("businessName", settings.businessName),
                    phone = s.optString("phone", ""),
                    email = s.optString("email", ""),
                    address = s.optString("address", ""),
                    defaultTaxRatePercent = s.optDouble("defaultTaxRatePercent", 0.0),
                    paymentDetails = s.optString("paymentDetails", settings.paymentDetails),
                    paymentTerms = s.optString("paymentTerms", settings.paymentTerms),
                    logoUri = s.optString("logoUri", ""),
                    darkMode = s.optBoolean("darkMode", false)
                )
            }
            val customArray = root.optJSONArray("customRateNames") ?: JSONArray()
            for (i in 0 until customArray.length()) {
                customRateNames.add(customArray.optString(i))
            }
            counterMonth = root.optString("counterMonth", currentMonth())
            counterCount = root.optInt("counterCount", 0)
            testUnlocked = root.optBoolean("testUnlocked", false)
            rollCounterIfNeeded()
        } catch (e: Exception) {
            // Corrupt local data must never crash the app; start clean.
            jobs = mutableListOf()
        }
    }

    private fun jobToJson(job: Job): JSONObject = JSONObject().apply {
        put("id", job.id)
        put("createdAt", job.createdAt)
        put("customer", job.customer)
        put("problem", job.problem)
        put("workSummary", job.workSummary)
        put("reportNotes", job.reportNotes)
        put("paymentTerms", job.paymentTerms)
        put("transcript", job.transcript)
        put("taxRatePercent", job.taxRatePercent)
        put("status", job.status)
        put("documentsCreated", job.documentsCreated)
        put("estimatePath", job.estimatePath)
        put("invoicePath", job.invoicePath)
        put("reportPath", job.reportPath)
        put("isSample", job.isSample)
        put("items", JSONArray().apply {
            for (item in job.items) {
                put(JSONObject().apply {
                    put("name", item.name)
                    put("price", item.price)
                    put("fromRates", item.fromRates)
                })
            }
        })
    }

    private fun jobFromJson(obj: JSONObject): Job {
        val items = mutableListOf<LineItem>()
        val itemsArray = obj.optJSONArray("items") ?: JSONArray()
        for (i in 0 until itemsArray.length()) {
            val itemObj = itemsArray.getJSONObject(i)
            items.add(
                LineItem(
                    name = itemObj.optString("name", ""),
                    price = itemObj.optDouble("price", 0.0),
                    fromRates = itemObj.optBoolean("fromRates", false)
                )
            )
        }
        return Job(
            id = obj.optLong("id", System.currentTimeMillis()),
            createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
            customer = obj.optString("customer", ""),
            problem = obj.optString("problem", ""),
            workSummary = obj.optString("workSummary", ""),
            reportNotes = obj.optString("reportNotes", ""),
            paymentTerms = obj.optString("paymentTerms", ""),
            transcript = obj.optString("transcript", ""),
            items = items,
            taxRatePercent = obj.optDouble("taxRatePercent", 0.0),
            status = obj.optString("status", Job.STATUS_DRAFT),
            documentsCreated = obj.optBoolean("documentsCreated", false),
            estimatePath = obj.optString("estimatePath", ""),
            invoicePath = obj.optString("invoicePath", ""),
            reportPath = obj.optString("reportPath", ""),
            isSample = obj.optBoolean("isSample", false)
        )
    }

    companion object {
        const val FREE_PER_MONTH = 5
        private const val KEY_DATA = "data_v1"

        fun currentMonth(): String =
            SimpleDateFormat("yyyy-MM", Locale.US).format(Date())

        /** Starter HVAC price book. Every price is editable in My Rates. */
        fun defaultRates(): LinkedHashMap<String, Double> = linkedMapOf(
            "Service call" to 89.0,
            "Capacitor replacement" to 145.0,
            "Condenser coil cleaning" to 75.0,
            "Evaporator coil cleaning" to 95.0,
            "Labor" to 120.0,
            "Tune-up / maintenance" to 129.0,
            "Refrigerant recharge" to 180.0,
            "Filter replacement" to 35.0,
            "Thermostat replacement" to 220.0,
            "Contactor replacement" to 140.0,
            "Condenser fan motor replacement" to 350.0,
            "Blower motor replacement" to 450.0,
            "Igniter replacement" to 165.0,
            "Flame sensor cleaning" to 45.0,
            "Drain cleaning" to 95.0,
            "Hard start kit" to 160.0,
            "Surge protector" to 180.0
        )
    }
}
