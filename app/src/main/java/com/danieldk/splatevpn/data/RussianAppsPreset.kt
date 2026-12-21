package com.danieldk.splatevpn.data

/**
 * Curated lists of regional government, banking, marketplace, messenger, and local ecosystem
 * Android package IDs / prefixes for system-level VPN bypass (Per-App EXCLUDE mode).
 * Supports Russia (RU), China (CN), and Iran (IR).
 */
internal object RussianAppsPreset {
    private val ruExactPackages = setOf(
        // Government & state services
        "ru.rostel",
        "ru.mos.app",
        "ru.mos.transport",
        "ru.nalog.lkfl",
        "ru.nalog.mybusiness",
        "ru.fssp.mobile",
        "com.octopod.russianpost.client.android",
        "ru.rzd.pass",
        "ru.rzd.app",
        // Messengers & social (MAX, VK, OK, Rutube, Mail)
        "ru.oneme.app",
        "ru.vk.max",
        "com.vkontakte.android",
        "com.vk.im",
        "com.vk.calls",
        "com.vk.vkvideo",
        "com.vk.clips",
        "ru.ok.android",
        "ru.ok.live",
        "ru.mail.mailapp",
        "ru.mail.cloud",
        "ru.rutube.app",
        "ru.dublgis.dgismobile",
        "com.avito.android",
        "ru.kinopoisk",
        "ru.drom.auto.android",
        "ru.auto.ara",
        "ru.cian.main",
        // Marketplaces & delivery
        "ru.ozon.app.android",
        "com.wildberries.ru",
        "ru.sbermegamarket.app",
        "com.lamoda.lite",
        "ru.samokat.app",
        "ru.tander.magnit",
        "ru.pyaterochka.app.browser",
        "ru.perekrestok.app",
        "ru.kuper.app",
        "ru.sbermarket.app",
        "ru.dns.shop.android",
        "ru.mvideo.app",
        "ru.citilink.app",
        "ru.detmir.app",
        "ru.goldapple.app",
        "ru.dodopizza.app",
        // Banks & payment systems
        "ru.sberbankmobile",
        "ru.sberbankmobile_alpha",
        "com.idamob.tinkoff.android",
        "ru.tinkoff.investing",
        "ru.tinkoff.sme",
        "ru.alfabank.mobile.android",
        "ru.alfabank.oavdo.amc",
        "ru.vtb24.mobilebanking.android",
        "ru.vtb.invest",
        "ru.raiffeisennews",
        "ru.gazprombank.android.mobilebank.app",
        "ru.sovcombank.halva.v1",
        "ru.psbank.mobile",
        "ru.rshb.dbo",
        "ru.mts.bank",
        "ru.ozon.fintech.finance",
        "ru.wb.pay",
        "ru.nspk.mirpay",
        "ru.nspk.sbpay",
        "ru.yoo.money",
        // Telecom
        "ru.mts.mymts",
        "ru.beeline.services",
        "ru.megafon.mlk",
        "ru.tele2.mytele2",
        "ru.yota.android",
        "ru.rt.lk",
        "ru.domru.lk"
    )

    private val ruPackagePrefixes = listOf(
        "ru.gosuslugi.",
        "ru.yandex.",
        "com.yandex.",
        "ru.sberbank.",
        "ru.sber.",
        "ru.tinkoff.",
        "ru.tbank.",
        "ru.alfabank.",
        "ru.vtb.",
        "ru.ozon.",
        "ru.wildberries.",
        "ru.vk.",
        "com.vk.",
        "ru.mts.",
        "ru.megafon.",
        "ru.beeline.",
        "ru.tele2.",
        "ru.mail.",
        "ru.nspk.",
        // Russian DBO / white-label mobile banking platforms (cover ~200+ regional CBR banks)
        "ru.ftc.",
        "ru.faktura.",
        "com.cft.",
        "com.bssys.",
        "ru.isimplelab.",
        "com.isimplelab.",
        "ru.bifit.",
        "com.bifit.",
        "ru.bpc.",
        "ru.rstyle."
    )

    private val cnExactPackages = setOf(
        // Super-apps, messengers & social
        "com.tencent.mm",
        "com.tencent.mobileqq",
        "com.eg.android.alipaygphone",
        "com.ss.android.ugc.aweme",
        "com.xingin.xhs",
        "tv.danmaku.bili",
        "com.sina.weibo",
        "com.zhihu.android",
        "com.smile.gifmaker",
        // Marketplaces & local services
        "com.taobao.taobao",
        "com.tmall.wireless",
        "com.jingdong.app.mall",
        "com.xunmeng.pinduoduo",
        "com.sankuai.meituan",
        "me.ele",
        "com.sdu.didi.psnger",
        "com.autonavi.minimap",
        "ctrip.android.view",
        "com.mobileticket",
        "com.dianping.v1",
        // Banks & government
        "com.icbc",
        "cmb.pb",
        "com.chinamworld.main",
        "com.android.bankabc",
        "com.chinamworld.bocmbci",
        "com.bankcomm.bankcomm",
        "com.unionpay",
        "cn.gov.tax.its",
        "cn.gov.pbc.dcep"
    )

    private val cnPackagePrefixes = listOf(
        "com.baidu.",
        "com.tencent.",
        "com.taobao.",
        "com.alibaba.",
        "com.alipay.",
        "com.netease.",
        "com.ss.android.ugc.",
        "com.sankuai."
    )

    private val irExactPackages = setOf(
        // Local messengers & social
        "app.rbmain.a",
        "ir.eitaa.messenger",
        "ir.nasim",
        "mobi.mmdt.ottplus",
        "com.gapafzar.messenger",
        "net.igap",
        "com.aparat",
        "com.aparat.filimo",
        // Marketplaces, transport & maps
        "cab.snapp.passenger",
        "com.zoodfood.android",
        "com.digikala",
        "ir.divar",
        "ir.sheypoor.android",
        "com.farsitel.bazaar",
        "ir.mservices.market",
        "org.rajman.neshan.traffic.tehran.navigator",
        "ir.balad",
        "taxi.tap30.passenger",
        // Banks & payments
        "com.samanpr.blu",
        "com.asanpardakht.android",
        "ir.sep.android.mobilebanking",
        "com.bmi.bam",
        "ir.tejaratbank.tata.mobile.android.tejarat",
        "ir.bsi.mobilebank",
        "com.bpm.mobilebank",
        "ir.banksepah.mobilebank",
        "com.tosan.mobilebanking"
    )

    private val irPackagePrefixes = listOf(
        "cab.snapp.",
        "ir.eitaa.",
        "ir.divar.",
        "ir.mci.",
        "ir.irancell.",
        "ir.rightel."
    )

    fun isRegionalApp(packageName: String, region: RoutingRegion): Boolean {
        val normalized = packageName.trim().lowercase()
        if (normalized.isEmpty()) return false
        return when (region) {
            RoutingRegion.RUSSIA -> normalized in ruExactPackages ||
                ruPackagePrefixes.any { normalized.startsWith(it) } ||
                isRussianBankHeuristic(normalized)
            RoutingRegion.CHINA -> normalized in cnExactPackages || cnPackagePrefixes.any { normalized.startsWith(it) }
            RoutingRegion.IRAN -> normalized in irExactPackages || irPackagePrefixes.any { normalized.startsWith(it) }
            RoutingRegion.INTERNATIONAL -> false
        }
    }

    private fun isRussianBankHeuristic(normalizedPackage: String): Boolean {
        if (!normalizedPackage.startsWith("ru.")) return false
        return normalizedPackage.contains("bank") ||
            normalizedPackage.endsWith(".dbo") ||
            normalizedPackage.contains(".dbo.")
    }

    fun isRussianApp(packageName: String): Boolean = isRegionalApp(packageName, RoutingRegion.RUSSIA)

    fun matchPackagesForRegion(packageNames: Iterable<String>, region: RoutingRegion): Set<String> =
        if (region == RoutingRegion.INTERNATIONAL) emptySet()
        else packageNames.asSequence().filter { isRegionalApp(it, region) }.toSet()

    fun matchPackages(packageNames: Iterable<String>): Set<String> =
        matchPackagesForRegion(packageNames, RoutingRegion.RUSSIA)
}
