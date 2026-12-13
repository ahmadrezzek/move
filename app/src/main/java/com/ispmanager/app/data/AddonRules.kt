package com.ispmanager.app.data

private const val TEST_DOMAINS = "speedtest.net speedtestcustom.com speedtest.googlefiber.net speed.cloudflare.com speedof.me fast.com testmy.net"
enum class Addon(val id: String, val title: String, val defaults: String = "", val speed: Boolean = false) {
    WHATSAPP("whatsapp","WhatsApp","whatsapp.com whatsapp.net wa.me",true),
    PUBG("pubg","PUBG Mobile","pubgmobile.com igamecj.com proximabeta.net gpubgm.com",true),
    TEST("testSpeed","Speed test allowance",TEST_DOMAINS,true),
    BLOCK("testBlock","Block speed tests",TEST_DOMAINS),
    FAMILY("family","Family protection","pornhub.com xvideos.com xnxx.com xhamster.com"),
    TETHER("antiShare","Hotspot sharing protection"),
    REDIRECT("localDns","Local DNS redirect"),
    ORDER("queueOrder","Hotspot queue order");
    val tag get() = "aram43-$id"
    fun conflicts(other: Addon) = (this == TEST && other == BLOCK) || (this == BLOCK && other == TEST)
}

data class Rule(val path:String, val fields:Map<String,String>)
data class AddonInput(val subnet:String, val domains:String, val lan:String,
                      val mainDown:String, val mainUp:String, val down:String, val up:String)

object AddonRules {
    const val DNS = "/ip/dns/static"
    const val NAT = "/ip/firewall/nat"
    const val MARK = "/ip/firewall/mangle"
    const val FILTER = "/ip/firewall/filter"
    const val QUEUE = "/queue/simple"
    const val PROFILE = "/ip/hotspot/user/profile"

    fun subnet(value:String): Boolean {
        val ip=value.substringBefore('/')
        val bits=value.substringAfter('/',"").toIntOrNull() ?: return false
        if (!SetupRules.localIp(ip) || bits !in 8..32 || value!="$ip/$bits") return false
        val min = when(ip.substringBefore('.')) { "10" -> 8; "172" -> 12; else -> 16 }
        val number=ip.split('.').fold(0L){ v,n->v*256+n.toLong() }
        return bits>=min && number % (1L shl (32-bits))==0L
    }

    fun rules(kind:Addon, input:AddonInput):List<Rule> = buildList {
        require(kind!=Addon.ORDER)
        val net=input.subnet.trim()
        require(subnet(net)) { "Enter a private IPv4 network in CIDR notation" }
        fun rule(path:String,vararg fields:Pair<String,String>) {
            add(Rule(path,mapOf(*fields)))
        }
        if(kind==Addon.REDIRECT) {
            require(input.lan.isNotBlank()) { "Choose a hotspot interface" }
            for(protocol in listOf("udp","tcp")) rule(NAT,"chain" to "dstnat","action" to "redirect",
                "in-interface" to input.lan,"src-address" to net,"protocol" to protocol,"dst-port" to "53","to-ports" to "53")
            return@buildList
        }
        if(kind==Addon.TETHER) {
            require(input.lan.isNotBlank()) { "Choose a hotspot interface" }
            rule(MARK,"chain" to "postrouting","dst-address" to net,"out-interface" to input.lan,
                "action" to "change-ttl","new-ttl" to "set:1","passthrough" to "yes")
            return@buildList
        }
        val domains=input.domains.lowercase().trim().split(Regex("[,،\\s]+")).distinct()
        val label=Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")
        require(domains.size in 1..80 && domains.all { d ->
            d.length<=253 && d.contains('.') && d.split('.').all(label::matches) &&
                d.substringAfterLast('.').matches(Regex("[a-z]{2,63}"))
        }) { "Enter 1 to 80 valid domains" }
        for(domain in domains) rule(DNS,"name" to domain,"type" to "FWD",
            "match-subdomain" to "yes","address-list" to kind.tag)
        if(kind.speed) {
            fun rate(cap:String, line:String): Long {
                fun kbps(s:String) = s.trim().takeIf { it.matches(Regex("[0-9]{1,6}([.][0-9]{1,3})?")) }
                    ?.toBigDecimal()?.movePointRight(3)?.toLong() ?: 0L
                val n=kbps(cap)
                require(kbps(line) in 1 until n) { "Both limits must exceed the main line speeds" }
                return n*1000
            }
            val max="${rate(input.up,input.mainUp)}/${rate(input.down,input.mainDown)}"
            rule(QUEUE,"name" to kind.tag,"target" to net,"packet-marks" to kind.tag,"max-limit" to max)
            for(upload in listOf(true,false)) {
                val local=if(upload) "src" else "dst"
                val remote=if(upload) "dst" else "src"
                rule(MARK,"chain" to "forward","action" to "mark-packet","$local-address" to net,
                    "$remote-address-list" to kind.tag,"new-packet-mark" to kind.tag,"passthrough" to "no")
            }
        } else rule(FILTER,"chain" to "forward","action" to "drop","src-address" to net,
            "dst-address-list" to kind.tag)
    }
}
