package app.meineschule.expressive.data

import kotlinx.coroutines.async
import app.meineschule.expressive.core.*
import app.meineschule.expressive.net.ApiClient
import app.meineschule.expressive.net.PortalClient
import kotlinx.serialization.json.*
import java.time.LocalDate

/** Repositories: dünne Wrapper um die in der Doku belegten Endpunkte (siehe docs/API-MAPPING.md). Nichts erfunden. */
class Repos(private val api: ApiClient, private val portal: PortalClient, val e2e: E2eStore? = null) {
    /** Eigene User-ID (für „meine Reaktion“); wird von Session gesetzt. */
    @Volatile var meId: String? = null
    private fun q(vararg p: Pair<String, String?>): String = p.filter { !it.second.isNullOrEmpty() }.joinToString("&") { "${it.first}=${Urls.seg(it.second!!)}" }.let { if (it.isEmpty()) "" else "?$it" }
    private fun seg(s: String) = Urls.seg(s)

    /** Zusatz-Chats für Text-Dateien: Hauptchat-ID (klein) → IDs der Zusatz-Chats. Werden aus der Chatliste herausgefiltert. */
    val shadowChats = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()
    val school = SchoolRepo(); val messenger = MessengerRepo(); val calendar = CalendarRepo(); val media = MediaRepo(); val hip = HipRepo()
    val protocols = ProtocolRepo(); val lost = LostRepo(); val absence = AbsenceRepo(); val care = CareRepo()

    inner class SchoolRepo {
        suspend fun profile(): Profile = J(api.get(api.global("Profile"))).let { p -> Profile(p.str("userId").orEmpty(), p.str("displayName").orEmpty(), p.arr("schools").map { ProfileSchool(it.str("name").orEmpty(), it.str("tag").orEmpty()) }) }
        suspend fun index(): SchoolInfo = J(api.get(api.scoped("School/Index"))).let { s ->
            SchoolInfo(s.str("name").orEmpty(), s.strings("roles"), s.arr("features").map { it.raw?.toString()?.trim('"').orEmpty() }, s.arr("students").map { it.toStudent() },
                s.arr("links").map { SchoolLink(it.str("title").orEmpty(), it.str("url").orEmpty(), it.str("appMode") ?: "Disabled") }, s.arr("translationLanguages").map { Language(it.str("key", "id", "code").orEmpty(), it.str("name", "displayName") ?: it.str("key").orEmpty()) },
                s.bool("userHasHIPAccess") == true, s.bool("canUseMessenger") != false, s.bool("canCreateAbsences") == true, s.bool("canCreateLostAndFound") == true,
                s.bool("canCreateProtocol") == true, s.bool("canCreateMediaItems") == true, s.bool("canCreateCalendarItems") == true, s.bool("hasStudentProperties") == true)
        }
        suspend fun state(): SchoolState = J(api.get(api.scoped("School/State"))).let { s ->
            fun ids(k: String) = s.arr(k).map { it.str("chatId", "id") ?: it.raw?.toString()?.trim('"').orEmpty() }
            val raw = SchoolState(ids("unreadChatItems"), ids("notConfirmedCalenderItems"), ids("notConfirmedMediaItems"), s.int("unreadChatMessageCount") ?: 0)
            // Der Server zählt auch Hilfs-Chats (Schlüssel, Datei-Text) mit. Die gehören nicht zu den echten Nachrichten:
            // als gelesen markieren und aus Zähler/Liste herausrechnen.
            if (raw.unreadChatMessageCount == 0 && raw.unreadChatIds.isEmpty()) raw
            else runCatching { val (real, _) = messenger.splitHelpers(messenger.rawIndex()); raw.copy(unreadChatIds = real.filter { it.unread > 0 }.map { it.id }, unreadChatMessageCount = real.sumOf { it.unread }) }.getOrDefault(raw)
        }
        suspend fun users(ids: List<String>): Map<String, String> = J.list(api.post(api.global("Users"), JsonArray(ids.map { JsonPrimitive(it) }))).associate { it.str("id").orEmpty() to it.str("displayname", "displayName").orEmpty() }
        suspend fun userInfo(id: String): List<String> = J(api.get(api.scoped("School/UserInfo/${seg(id)}"))).strings("relations")
        suspend fun student(id: String): StudentInfo = J(api.get(api.scoped("School/Student/${seg(id)}"))).toStudentInfo()
        suspend fun classes(): List<IdName> = J.list(api.get(api.scoped("School/StudentClasses"))).map { it.toIdName() }
        suspend fun groups(): List<IdName> = J.list(api.get(api.scoped("School/StudentGroups"))).map { it.toIdName() }
        suspend fun studentsOf(scope: String, id: String): List<Student> = J.list(api.get(api.scoped("School/Students/${if (scope == "SG") "SG" else "SC"}/${seg(id)}"))).map { it.toStudent() }
        /** Empfängerindex (Struktur nicht vollständig dokumentiert): alle Objekte mit `key` werden als KeyText übernommen. */
        suspend fun recipients(): List<Recipient> {
            val out = mutableListOf<Recipient>()
            fun walk(e: JsonElement?) { when (e) { is JsonArray -> e.forEach { walk(it) }; is JsonObject -> { if (e.keys.any { it.equals("key", true) }) J(e).let { out += it.toRecipient() } else e.values.forEach { walk(it) } }; else -> {} } }
            walk(api.get(api.scoped("School/Recipients"))); return out
        }
        suspend fun searchRecipients(term: String): List<Recipient> = J.list(api.get(api.scoped("School/SearchRecipients/${seg(term)}"))).map { it.toRecipient() }
        private fun J.toRecipient() = Recipient(str("key").orEmpty(), str("text").orEmpty(), str("information", "info"), str("source"))
        /** One-Time-Token unmittelbar vor dem Öffnen anfordern; wird weder gespeichert noch geloggt. Gibt die Browser-URL zurück. */
        suspend fun webLoginUrl(path: String, origin: String, schoolTag: String): String {
            val token = J(api.post(api.global("OneTimeToken"))).str("token") ?: throw ApiException(ErrorKind.Server, "Kein One-Time-Token")
            val back = "/$schoolTag/${path.trimStart('/')}"
            return "$origin/Account/Login?token=${Urls.seg(token)}&inapp=1&returnurl=${Urls.seg(back)}"
        }
        fun avatarUrl(userId: String, w: Int = 96) = "${api.origin}/Account/Image/${seg(userId)}?w=$w"
    }

    inner class MessengerRepo {
        suspend fun rawIndex(search: String? = null, category: String? = null): List<Chat> = J.list(api.get(api.scoped("Messenger/Index${q("searchquery" to search, "category" to category)}"))).map { it.toChat() }
        /** Chatliste ohne Zusatz-Chats für Text-Dateien (diese werden gemerkt und als gelesen markiert). */
        suspend fun index(search: String? = null, category: String? = null): List<Chat> {
            return splitHelpers(rawIndex(search, category)).first.map { c -> if (E2e.isMsg(c.teaser)) c.copy(teaser = E2e.LABEL) else c }
        }
        /** Trennt Hilfs-Chats ab (merkt sie, markiert ungelesene als gelesen). Ergebnis: (echte Chats, Hilfs-Chats). */
        suspend fun splitHelpers(all: List<Chat>): Pair<List<Chat>, List<Chat>> {
            val real = ArrayList<Chat>(); val helpers = ArrayList<Chat>()
            for (c in all) { val main = TextFile.shadowMainId(c.name)
                if (main == null) { real += c; continue }
                helpers += c; shadowChats.getOrPut(main) { java.util.concurrent.ConcurrentHashMap.newKeySet() } += c.id
                if (c.unread > 0) runCatching { markAllRead(c.id) } }
            return real to helpers
        }
        /** Markiert alle ungelesenen Nachrichten ausdrücklich (nicht nur per leerer Auswahl) als gelesen. */
        suspend fun markAllRead(chatId: String) {
            val ids = J.list(api.get(api.scoped("Messenger/Chat/${seg(chatId)}/Items?page=1&pagesize=50"))).filter { it.bool("isRead") == false }.mapNotNull { it.str("id") }
            markRead(chatId, ids)
        }
        suspend fun refreshShadows() { index() }
        /** Zusatz-Chat zum Hauptchat finden oder mit denselben Teilnehmenden anlegen. */
        suspend fun ensureShadow(mainId: String): String {
            val key = mainId.lowercase(); shadowChats[key]?.firstOrNull()?.let { return it }
            refreshShadows(); shadowChats[key]?.firstOrNull()?.let { return it }
            val rec = otherRecipients(mainId)
            require(rec.isNotEmpty()) { "Keine Teilnehmenden gefunden" }
            val id = create(TextFile.shadowName(mainId), rec, reuse = false, authorsLimited = false) ?: error("Zusatz-Chat nicht erstellt")
            shadowChats.getOrPut(key) { java.util.concurrent.ConcurrentHashMap.newKeySet() } += id
            return id
        }
        /** Teilnehmende des Chats ohne mich, im Serverformat `key=Anzeigename`. */
        private suspend fun otherRecipients(chatId: String): List<String> { val me = meId?.lowercase()
            return info(chatId).arr("recipients", "members", "participants", "users").mapNotNull { x ->
                val (k, t) = (x.raw as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.let(::parseRecord) ?: (x.str("key", "id", "userId").orEmpty() to x.str("text", "displayName", "name").orEmpty())
                if (k.isBlank() || (me != null && k.lowercase().endsWith(me))) null else if (t.isBlank()) k else "$k=$t" } }

        // ---- Ende-zu-Ende-Verschlüsselung (nur 1:1-Chats), Protokoll siehe docs/e2e.md ----
        private val peerCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>(); private val lastShadowRefresh = java.util.concurrent.ConcurrentHashMap<String, Long>()
        /** true, wenn der Chat genau eine weitere Person (kein Gruppen-Eintrag) enthält. */
        suspend fun e2eAvailable(chatId: String): Boolean { if (e2e == null) return false
            return peerCache.getOrPut(chatId.lowercase()) { runCatching { otherRecipients(chatId).let { it.size == 1 && it[0].startsWith("U:USER:", true) } }.getOrDefault(false) } }
        private fun decMsg(chatId: String, m: Message): Message { val st = e2e ?: return m; var r = m
            if (E2e.isMsg(r.content)) { val p = st.decrypt(chatId, r.content); r = r.copy(content = p ?: "🔒 Nachricht kann nicht entschlüsselt werden (Schlüssel fehlt).", enc = if (p != null) 1 else 2) }
            if (E2e.isMsg(r.replyContent)) r = r.copy(replyContent = st.decrypt(chatId, r.replyContent!!) ?: E2e.LABEL)
            return r }
        private suspend fun e2ePublish(chatId: String, flag: Boolean) { val st = e2e ?: return; send(ensureShadow(chatId), E2e.keyMsg(st.identity.pub, flag)) }
        /** Ankündigung des Gegenübers im Hilfs-Chat auswerten (beim Öffnen des Chats und regelmäßig). */
        suspend fun e2eSync(chatId: String) { val st = e2e ?: return; if (!e2eAvailable(chatId)) return
            val k = chatId.lowercase(); var sid = shadowChats[k]?.firstOrNull()
            if (sid == null && System.currentTimeMillis() - (lastShadowRefresh[k] ?: 0) > 60_000) { lastShadowRefresh[k] = System.currentTimeMillis(); refreshShadows(); sid = shadowChats[k]?.firstOrNull() }
            if (sid == null) { if (!st.state(chatId).want) return; sid = ensureShadow(chatId) }
            val ann = items(sid, 1, 10).firstNotNullOfOrNull { m -> if (m.own == true) null else E2e.parseKey(m.content)?.let { m.id to it } } ?: return
            if (st.onPeerAnnounce(chatId, ann.second, ann.first)) e2ePublish(chatId, true) }
        suspend fun e2eEnable(chatId: String) { val st = e2e ?: return; require(e2eAvailable(chatId)) { "Verschlüsselung gibt es nur in Chats mit genau einer weiteren Person." }
            st.update(chatId) { it.copy(want = true) }; e2ePublish(chatId, true); e2eSync(chatId) }
        suspend fun e2eDisable(chatId: String) { val st = e2e ?: return; st.update(chatId) { it.copy(want = false) }; runCatching { e2ePublish(chatId, false) } }
        /** Neuen/geänderten Schlüssel des Gegenübers akzeptieren und selbst zusagen. */
        suspend fun e2eAcceptPending(chatId: String) { val st = e2e ?: return; val p = st.pending.value[chatId.lowercase()] ?: return; st.accept(chatId, p.pub, p.annId); e2ePublish(chatId, true) }

        suspend fun categories(): List<IdName> = J.list(api.get(api.scoped("Messenger/Categories"))).map { it.toIdName() }
        /** [recipients] im Serverformat `key=Anzeigename` (wie die Original-App), z. B. `U:USER:{id}=Max Muster`. */
        suspend fun create(name: String?, recipients: List<String>, reuse: Boolean = true, authorsLimited: Boolean = false): String? {
            val body = buildJsonObject { put("recipients", JsonArray(recipients.map { JsonPrimitive(it) })); put("name", name?.takeIf { it.isNotBlank() }?.let { JsonPrimitive(it) } ?: JsonNull); put("useExisting", reuse); put("authorsLimited", authorsLimited) }
            return J(api.post(api.scoped("Messenger/Chat/Create"), body)).str("id", "chatId")
        }
        suspend fun editData(id: String): J = J(api.get(api.scoped("Messenger/Chat/${seg(id)}/Edit")))
        suspend fun editSave(id: String, recipients: List<String>, name: String?, authorsLimited: Boolean, authors: List<JsonElement>) {
            api.patch(api.scoped("Messenger/Chat/${seg(id)}/Edit"), buildJsonObject { put("id", id); put("recipients", JsonArray(recipients.map { JsonPrimitive(it) })); put("name", name?.takeIf { it.isNotBlank() }?.let { JsonPrimitive(it) } ?: JsonNull); put("authorsLimited", authorsLimited); put("authors", JsonArray(if (authorsLimited) authors else emptyList())) })
        }
        suspend fun remove(id: String) { api.delete(api.scoped("Messenger/Chat/${seg(id)}")) }
        suspend fun mute(id: String, v: Boolean) { api.post(api.scoped("Messenger/Chat/${seg(id)}/Mute"), buildJsonObject { put("isSilent", v) }) }
        suspend fun pin(id: String, v: Boolean) { api.post(api.scoped("Messenger/Chat/${seg(id)}/Pin"), buildJsonObject { put("isPinned", v) }) }
        suspend fun markUnread(id: String) { api.post(api.scoped("Messenger/Chat/${seg(id)}/MarkAsUnread"), buildJsonObject {}) }
        suspend fun chat(id: String): Chat = J(api.get(api.scoped("Messenger/Chat/${seg(id)}"))).toChat()
        suspend fun deleteChat(id: String) { api.delete(api.scoped("Messenger/Chat/${seg(id)}")) }
        /** Teilnehmerliste kann in `Edit` vollständiger sein als in `Info` – beide werden zusammengeführt. */
        suspend fun edit(id: String): J = J(api.get(api.scoped("Messenger/Chat/${seg(id)}/Edit")))
        suspend fun info(id: String): J = J(api.get(api.scoped("Messenger/Chat/${seg(id)}/Info")))
        suspend fun items(id: String, page: Int = 1, size: Int = 30): List<Message> = J.list(api.get(api.scoped("Messenger/Chat/${seg(id)}/Items?page=$page&pagesize=$size"))).map { decMsg(id, it.toMessage(meId)) }
        suspend fun before(id: String, msgId: String): List<Message> = J.list(api.get(api.scoped("Messenger/Chat/${seg(id)}/ItemsBefore/${seg(msgId)}"))).map { decMsg(id, it.toMessage(meId)) }
        suspend fun after(id: String, msgId: String): List<Message> = J.list(api.get(api.scoped("Messenger/Chat/${seg(id)}/ItemsAfter/${seg(msgId)}?maxitems=1000"))).map { decMsg(id, it.toMessage(meId)) }
        /** `tempId` nur mitsenden, wenn vorher eine Datei per [upload] hochgeladen wurde (wie die Original-App). */
        suspend fun send(chatId: String, content: String, tempId: String? = null, replyTo: String? = null): Message {
            var body = content; val st = e2e
            if (st != null && content.isNotEmpty()) { val s = st.state(chatId)
                if (s.want && st.pending.value[chatId.lowercase()]?.changed == true) error("Der Schlüssel deines Gegenübers hat sich geändert – bitte zuerst in den Verschlüsselungs-Details prüfen.")
                if (s.on) body = st.encrypt(chatId, content) }
            // „Nachrichten verstecken“: Marker für normale Clients unsichtbar (docs/stealth.md). Verändert der Server die Zeichen → Option aus, Nachricht im Alt-Format neu senden.
            val hide = Stealth.hideMsg && (body.contains(E2e.MSG_START) || body.contains(E2e.KEY_START) || body.contains(TextFile.REF_START))
            val wire = if (hide) Stealth.conceal(body, if (body.contains(E2e.MSG_START)) E2e.LABEL else if (body.contains(E2e.KEY_START)) "🔑 Schlüsselaustausch" else "") else body
            suspend fun post(c: String) = J(api.post(api.scoped("Messenger/Chat/${seg(chatId)}/Create"), buildJsonObject { put("content", c); tempId?.let { put("tempId", it) }; replyTo?.let { put("replyToMessageId", it) } }))
            var resp = post(wire)
            if (hide && !Stealth.intact(resp.str("content").orEmpty(), wire)) { Stealth.autoOff(); resp.str("id", "messageId")?.let { runCatching { delete(chatId, listOf(it)) } }; resp = post(body) }
            return decMsg(chatId, resp.toMessage(meId)) }
        suspend fun upload(chatId: String, tempId: String, bytes: ByteArray, mime: String, name: String) { api.upload(api.scoped("Messenger/Chat/${seg(chatId)}/Upload/${seg(tempId)}"), bytes, mime, name) }
        suspend fun forward(chatId: String, messageId: String): Message = J(api.post(api.scoped("Messenger/Chat/${seg(chatId)}/Forward"), JsonPrimitive(messageId))).toMessage()
        suspend fun delete(chatId: String, ids: List<String>) { api.post(api.scoped("Messenger/Chat/${seg(chatId)}/Delete"), buildJsonObject { put("ids", JsonArray(ids.map { JsonPrimitive(it) })) }) }
        suspend fun report(chatId: String, messageId: String, reason: String) { api.post(api.scoped("Messenger/Chat/${seg(chatId)}/Report/${seg(messageId)}"), buildJsonObject { put("reason", reason) }) }
        suspend fun markRead(chatId: String, ids: List<String>) { api.post(api.scoped("Messenger/Chat/${seg(chatId)}/MarkAsRead"), buildJsonObject { if (ids.isNotEmpty()) put("ids", JsonArray(ids.map { JsonPrimitive(it) })) }) }
        /** Emoji-Reaktion setzen; `null` entfernt die eigene Reaktion. */
        suspend fun react(chatId: String, messageId: String, emoji: String?) { api.post(api.scoped("Messenger/Chat/${seg(chatId)}/Vote/${seg(messageId)}"), buildJsonObject { put("vote", emoji?.let { JsonPrimitive(it) } ?: JsonNull) }) }
        fun downloadUrl(chatId: String, attId: String) = api.web("Messenger/Chat/${seg(chatId)}/Download/${seg(attId)}")
    }

    inner class CalendarRepo {
        suspend fun index(): List<CalendarEvent> = J.list(api.get(api.scoped("Calendar/Index"))).map { it.toCalendar() }
        suspend fun detail(id: String, lang: String?): CalendarEvent = J(api.get(api.scoped("Calendar/Detail/${seg(id)}${q("lang" to lang)}"))).toCalendar()
        /** `answer`: 1 = Zusagen, 2 = Absagen, 0 = Keine Antwort (aus dem Web-Client). */
        suspend fun confirm(id: String, answer: Int) { api.post(api.scoped("Calendar/Confirm/${seg(id)}"), buildJsonObject { put("answer", answer) }) }
    }

    inner class MediaRepo {
        suspend fun categories(): List<IdName> = J.list(api.get(api.scoped("Media/Categories"))).map { it.toIdName() }
        suspend fun index(filters: Map<String, String> = emptyMap()): List<MediaItem> = J.list(api.get(api.scoped("Media/Index${q(*filters.toList().toTypedArray())}"))).map { it.toMedia() }
        /** „Alle“: ohne Filter liefert der Server nicht zuverlässig alle Beiträge → Vereinigung aus ungefiltert und jeder Kategorie (parallel), neueste zuerst. */
        suspend fun indexAll(categoryIds: List<String>): List<MediaItem> = kotlinx.coroutines.coroutineScope {
            val base = async { runCatching { index() } }; val per = categoryIds.map { c -> async { runCatching { index(mapOf("category" to c)) } } }
            val results = listOf(base.await()) + per.map { it.await() }
            if (results.all { it.isFailure }) throw results.first().exceptionOrNull()!!
            results.flatMap { it.getOrDefault(emptyList()) }.distinctBy { it.id }.sortedByDescending { it.from ?: it.created ?: "" } }
        /** Die Detail-Antwort enthält weder Ersteller noch Aufrufe – beides steht nur in der Liste (`Media/Index`). */
        suspend fun detail(id: String, lang: String?): MediaItem {
            val d = J(api.get(api.scoped("Media/Detail/${seg(id)}${q("lang" to lang)}"))).toMedia()
            if (d.creator != null && d.views != null && d.creatorId != null) return d
            val l = runCatching { index().firstOrNull { it.id == id } }.getOrNull() ?: return d
            return d.copy(creator = d.creator ?: l.creator, views = d.views ?: l.views, creatorId = d.creatorId ?: l.creatorId)
        }
        suspend fun confirm(id: String) { api.post(api.scoped("Media/Confirm/${seg(id)}"), buildJsonObject {}) }
        suspend fun toggleLike(id: String) { api.post(api.scoped("Media/ToggleLike/${seg(id)}"), buildJsonObject {}) }
        fun imageUrl(id: String, w: Int = 512) = api.web("Media/Image/${seg(id)}?w=${app.meineschule.expressive.net.LowData.width(w)}")
        fun downloadUrl(attId: String) = api.web("Media/Download/${seg(attId)}")
    }

    inner class HipRepo {
        suspend fun students(): List<Student> = J(api.get(api.scoped("HIP/Index"))).let { r -> r.arr("students").ifEmpty { r.arr("Students") } }.map { it.toStudent() }
        /** HTML-Fragmente (content, contentCompact) – Bereinigung in HipParser. */
        suspend fun student(id: String): HipData = J(api.get(api.scoped("HIP/Student/${seg(id)}"))).let { HipParser.parse(listOf("content", "contentCompact").firstNotNullOfOrNull { k -> it.str(k)?.takeIf { v -> v.isNotBlank() } }) }
    }

    inner class ProtocolRepo {
        suspend fun index(): List<ProtocolItem> = J.list(api.get(api.scoped("Protocol/Index"))).map { it.toProtocol() }
        suspend fun detail(id: String): ProtocolDetail = J(api.get(api.scoped("Protocol/Detail/${seg(id)}"))).toProtocolDetail()
        fun downloadUrl(protocolId: String, attId: String) = api.web("Protocol/${seg(protocolId)}/download/${seg(attId)}")
    }

    inner class LostRepo {
        suspend fun index(): List<LostItem> = J.list(api.get(api.scoped("LostAndFound/Index"))).map { it.toLost() }
        suspend fun create(name: String, location: String): LostItem = J(api.post(api.scoped("LostAndFound/"), buildJsonObject { put("name", name); put("location", location) })).toLost()
        suspend fun update(item: LostItem) { api.patch(api.scoped("LostAndFound/"), buildJsonObject { put("id", item.id); put("name", item.name); put("location", item.location); put("text", item.text); put("found", item.found); put("isActive", item.isActive) }) }
        suspend fun remove(id: String) { api.delete(api.scoped("LostAndFound/${seg(id)}")) }
        suspend fun attach(id: String, bytes: ByteArray, mime: String) { api.upload(api.scoped("LostAndFound/${seg(id)}/Attachment"), bytes, mime, "photo.jpg") }
        fun imageUrl(id: String, w: Int = 512) = api.web("LostAndFound/Image/${seg(id)}?w=${app.meineschule.expressive.net.LowData.width(w)}")
    }

    inner class AbsenceRepo {
        suspend fun index(): AbsenceIndex = J(api.get(api.scoped("Absence/Report/Index"))).let { AbsenceIndex(it.arr("students").map { s -> s.toStudent() }, it.arr("categories").map { c -> c.toIdName() }, it.arr("lessons").map { l -> IdName(l.str("id", "index", "number") ?: "", l.str("displayName", "name") ?: l.str("id", "number").orEmpty()) }) }
        suspend fun byDate(d: LocalDate): J = J(api.get(api.scoped("Absence/Index/$d")))
        suspend fun reports(studentId: String): List<AbsenceReport> = J.list(api.get(api.scoped("Absence/Report/Student/${seg(studentId)}"))).map { it.toAbsenceReport() }
        private fun body(r: AbsenceReport) = buildJsonObject {
            r.id?.let { put("id", it) }; put("studentId", r.studentId); r.categoryId?.let { put("absenceCategoryId", it) }; r.from?.let { put("from", it) }; r.to?.let { put("to", it) }
            r.fromLesson?.let { put("fromLesson", it) }; r.toLesson?.let { put("toLesson", it) }; put("isFullDay", r.fullDay); r.text?.let { put("text", it) }
        }
        suspend fun create(r: AbsenceReport): AbsenceReport = J(api.post(api.scoped("Absence/Report/Student/${seg(r.studentId)}"), body(r))).toAbsenceReport()
        suspend fun update(r: AbsenceReport) { api.patch(api.scoped("Absence/Report/Student/${seg(r.studentId)}"), body(r)) }
        suspend fun remove(studentId: String, reportId: String) { api.delete(api.scoped("Absence/Report/Student/${seg(studentId)}/${seg(reportId)}")) }
        suspend fun attach(studentId: String, reportId: String, bytes: ByteArray, mime: String) { api.upload(api.scoped("Absence/Report/Student/${seg(studentId)}/${seg(reportId)}/Attachment"), bytes, mime, "report.jpg") }
        fun imageUrl(reportId: String, w: Int = 1024) = api.web("StudentAbsenceReport/Image/${seg(reportId)}?w=${app.meineschule.expressive.net.LowData.width(w)}")
    }

    inner class CareRepo {
        suspend fun index(): CareIndex = J(api.get(api.scoped("AfterSchoolCare/Parent/Index"))).let { CareIndex(it.arr("students").map { s -> s.toStudent() }, it.arr("pickupOptions").map { o -> PickupOption(o.str("id").orEmpty(), o.str("displayName", "name", "text").orEmpty()) }, it.int("pickupWeekDays")) }
        suspend fun byDate(d: LocalDate): List<CareEntry> = J.list(api.get(api.scoped("AfterSchoolCare/Parent/$d"))).map { it.toCareEntry() }
        /** Eine nicht-null Antwort bedeutet laut Client Erfolg. */
        suspend fun save(studentId: String, date: LocalDate, optionId: String?, memo: String?, weekDefaults: Set<java.time.DayOfWeek> = emptySet(), futureDefault: Boolean = false): Boolean {
            val body = buildJsonObject {
                put("date", date.toString()); optionId?.let { put("optionId", it) }; memo?.let { put("memo", it) }; put("isFutureDefault", futureDefault)
                val names = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"); java.time.DayOfWeek.entries.forEachIndexed { i, d -> if (weekDefaults.isNotEmpty()) put("is${names[i]}Default", d in weekDefaults) }
            }
            return api.post(api.scoped("AfterSchoolCare/Parent/Student/${seg(studentId)}"), body) != null
        }
        suspend fun remove(studentId: String, date: LocalDate) { api.delete(api.scoped("AfterSchoolCare/Parent/Student/${seg(studentId)}/$date")) }
    }

    /** Vertretungen/Änderungen eines Tages: Portal-Ansicht „Vertretungen“ (`view=replacements`) liefert `replacements` + `infos`. */
    suspend fun changes(date: LocalDate): DayChanges = ChangesParser.fromJson(date, portal.scheduleJson(api.school ?: throw ApiException(ErrorKind.Client, "Keine Schule"), date, null, null, null))
    suspend fun schedule(date: LocalDate, studentId: String?, cog: String? = null): Schedule = parseSchedule(portal.scheduleJson(api.school ?: throw ApiException(ErrorKind.Client, "Keine Schule"), date, studentId, cog))
}
