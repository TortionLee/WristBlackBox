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
 * - Explicitly enables one-time pending purchases per Billing Library 8+/9+ requirements.
 * - Handles PurchaseState.PENDING, unfetchedProductList, and bounded SERVICE_DISCONNECTED retry.
 * - Zero backend server required; entitlement is cached locally and verified via Play Store restore.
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

    private val _billingStatus = MutableStateFlow("Play 스토어 연결 대기 중")
    val billingStatus: StateFlow<String> = _billingStatus.asStateFlow()

    private var cachedProductDetails: ProductDetails? = null
    private var reconnectAttempts = 0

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
        _billingStatus.value = "Play 스토어 연결 중..."
        billingClient.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    reconnectAttempts = 0
                    queryProduct()
                    restorePurchases()
                } else {
                    _billingStatus.value = "결제 초기화 실패 (${result.responseCode})"
                }
            }

            override fun onBillingServiceDisconnected() {
                if (reconnectAttempts < MAX_RECONNECT_ATTEMPTS) {
                    reconnectAttempts += 1
                    _billingStatus.value = "Play 스토어 재연결 중 ($reconnectAttempts/$MAX_RECONNECT_ATTEMPTS)..."
                    connectAndRefresh()
                } else {
                    _billingStatus.value = "Play 스토어 연결이 끊어졌습니다. 구매 복원을 다시 눌러 주세요."
                }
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
                    if (!_entitlement.value.isProUnlocked) {
                        _billingStatus.value = "구매 가능 (${_formattedPrice.value})"
                    }
                } else if (productDetailsResult.unfetchedProductList.isNotEmpty()) {
                    _billingStatus.value = "상품 정보 조회 실패 (Play Console 상품 상태 확인 필요)"
                }
            } else {
                _billingStatus.value = "상품 조회 오류 (${billingResult.responseCode})"
            }
        }
    }

    fun launchProPurchase(activity: Activity): Boolean {
        if (!billingClient.isReady) {
            connectAndRefresh()
            _billingStatus.value = "Play 스토어 연결 중입니다. 잠시 후 다시 시도해 주세요."
            return false
        }
        val details = cachedProductDetails ?: run {
            queryProduct()
            _billingStatus.value = "상품 정보를 불러오는 중입니다. 잠시 후 다시 시도해 주세요."
            return false
        }
        val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
            .build()
        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productParams))
            .build()
        val result = billingClient.launchBillingFlow(activity, flowParams)
        if (result.responseCode != BillingClient.BillingResponseCode.OK) {
            _billingStatus.value = "결제 창 실행 실패 (${result.responseCode})"
            return false
        }
        return true
    }

    fun restorePurchases() {
        if (!billingClient.isReady) {
            connectAndRefresh()
            return
        }
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        billingClient.queryPurchasesAsync(params) { billingResult, purchases ->
            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                handlePurchaseList(purchases, fromRestore = true)
            } else {
                _billingStatus.value = "구매 복원 오류 (${billingResult.responseCode})"
            }
        }
    }

    override fun onPurchasesUpdated(billingResult: BillingResult, purchases: List<Purchase>?) {
        when (billingResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                if (!purchases.isNullOrEmpty()) {
                    handlePurchaseList(purchases, fromRestore = false)
                }
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> {
                _billingStatus.value = "결제가 취소되었습니다."
            }
            else -> {
                _billingStatus.value = "결제 오류 (${billingResult.responseCode})"
            }
        }
    }

    private fun handlePurchaseList(purchases: List<Purchase>, fromRestore: Boolean) {
        val matching = purchases.filter { it.products.contains(EntitlementState.PRO_PRODUCT_ID) }
        val purchased = matching.firstOrNull { it.purchaseState == Purchase.PurchaseState.PURCHASED }
        val pending = matching.firstOrNull { it.purchaseState == Purchase.PurchaseState.PENDING }

        when {
            purchased != null -> {
                acknowledgeIfNeeded(purchased)
                saveUnlocked(purchased.purchaseToken)
                _billingStatus.value = "Pro 잠금 해제 완료"
            }
            pending != null -> {
                _billingStatus.value = "결제 승인 대기 중(PENDING) — 완료 시 자동 해제됩니다."
            }
            fromRestore && !_entitlement.value.isProUnlocked -> {
                _billingStatus.value = "복원할 Pro 구매 내역이 없습니다."
            }
        }
    }

    private fun acknowledgeIfNeeded(purchase: Purchase) {
        if (purchase.isAcknowledged) return
        val params = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchase.purchaseToken)
            .build()
        billingClient.acknowledgePurchase(params) { result ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                _billingStatus.value = "구매 확인 재시도 예정 (${result.responseCode})"
            }
        }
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

    companion object {
        private const val MAX_RECONNECT_ATTEMPTS = 3
    }
}
