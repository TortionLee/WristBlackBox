package app.wristblackbox.mobile.data

import android.app.Activity
import android.content.Context
import app.wristblackbox.core.model.EntitlementState
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Google Play Billing Library 9.0.0 implementation for the one-time Pro Unlock (₩9,900).
 * Explicitly enables one-time pending purchases per Billing Library 8+/9+ requirements.
 * Zero backend server required; entitlement is cached locally and verified via Play Store restore.
 */
class BillingRepository(context: Context) : PurchasesUpdatedListener {

    private val prefs = context.getSharedPreferences("wbb_billing", Context.MODE_PRIVATE)

    private val _entitlement = MutableStateFlow(
        EntitlementState(
            isProUnlocked = prefs.getBoolean("pro_unlocked", false),
            purchaseToken = prefs.getString("purchase_token", null),
            lastVerifiedEpochMs = prefs.getLong("last_verified_ms", 0L)
        )
    )
    val entitlement: StateFlow<EntitlementState> = _entitlement.asStateFlow()

    private val _formattedPrice = MutableStateFlow("₩9,900")
    val formattedPrice: StateFlow<String> = _formattedPrice.asStateFlow()

    private var cachedProductDetails: ProductDetails? = null

    private val billingClient: BillingClient = BillingClient.newBuilder(context)
        .setListener(this)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder()
                .enableOneTimeProducts()
                .build()
        )
        .build()

    fun connectAndRefresh() {
        if (billingClient.isReady) {
            queryProduct()
            restorePurchases()
            return
        }
        billingClient.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    queryProduct()
                    restorePurchases()
                }
            }

            override fun onBillingServiceDisconnected() {
                // Retry automatically on next explicit refresh or paywall open
            }
        })
    }

    private fun queryProduct() {
        val productList = listOf(
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(EntitlementState.PRO_PRODUCT_ID)
                .setProductType(BillingClient.ProductType.INAPP)
                .build()
        )
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(productList)
            .build()

        billingClient.queryProductDetailsAsync(params) { billingResult, productDetailsResult ->
            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                val details = productDetailsResult.productDetailsList.firstOrNull()
                if (details != null) {
                    cachedProductDetails = details
                    details.oneTimePurchaseOfferDetails?.formattedPrice?.let { price ->
                        _formattedPrice.value = price
                    }
                }
            }
        }
    }

    fun launchProPurchase(activity: Activity): Boolean {
        val details = cachedProductDetails ?: return false
        val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
            .build()
        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productParams))
            .build()
        val result = billingClient.launchBillingFlow(activity, flowParams)
        return result.responseCode == BillingClient.BillingResponseCode.OK
    }

    fun restorePurchases() {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        billingClient.queryPurchasesAsync(params) { billingResult, purchases ->
            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                val proPurchase = purchases.firstOrNull { purchase ->
                    purchase.products.contains(EntitlementState.PRO_PRODUCT_ID) &&
                        purchase.purchaseState == Purchase.PurchaseState.PURCHASED
                }
                if (proPurchase != null) {
                    acknowledgeIfNeeded(proPurchase)
                    saveUnlocked(proPurchase.purchaseToken)
                }
            }
        }
    }

    override fun onPurchasesUpdated(billingResult: BillingResult, purchases: List<Purchase>?) {
        if (billingResult.responseCode != BillingClient.BillingResponseCode.OK || purchases == null) {
            return
        }
        purchases.forEach { purchase ->
            if (purchase.products.contains(EntitlementState.PRO_PRODUCT_ID) &&
                purchase.purchaseState == Purchase.PurchaseState.PURCHASED
            ) {
                acknowledgeIfNeeded(purchase)
                saveUnlocked(purchase.purchaseToken)
            }
        }
    }

    private fun acknowledgeIfNeeded(purchase: Purchase) {
        if (purchase.isAcknowledged) return
        val params = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchase.purchaseToken)
            .build()
        billingClient.acknowledgePurchase(params) { /* Handled idempotently on next restore */ }
    }

    private fun saveUnlocked(token: String) {
        val now = System.currentTimeMillis()
        prefs.edit()
            .putBoolean("pro_unlocked", true)
            .putString("purchase_token", token)
            .putLong("last_verified_ms", now)
            .apply()
        _entitlement.value = EntitlementState(
            isProUnlocked = true,
            purchaseToken = token,
            lastVerifiedEpochMs = now
        )
    }
}
