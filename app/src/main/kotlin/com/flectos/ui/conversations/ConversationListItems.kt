package com.flectos.ui.conversations

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.flectos.R
import com.flectos.data.local.entities.GroupEntity
import com.flectos.data.local.entities.PendingGroupInviteEntity
import com.flectos.data.local.entities.ProfileEntity
import com.flectos.ui.theme.FlectosBrand
import java.util.*

// ─── GroupConversationItem ────────────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GroupConversationItem(
    group: GroupEntity,
    memberCount: Int = 0,
    showExternalAvatars: Boolean = false,
    showConversationPreview: Boolean = true,
    draftText: String? = null,
    isPinned: Boolean = false,
    isMuted: Boolean = false,
    isManualUnread: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    // Il nome di ripiego NON sta piu' nel database: un gruppo senza nome ci
    // finiva come «Gruppo», e da li' restava italiano per sempre, anche in
    // un'app in inglese. Ora il database conserva la stringa vuota e la frase
    // si risolve qui, dove la lingua e' quella corrente.
    val nome = group.name.ifBlank { stringResource(R.string.conv_group_fallback) }
    var imageFailed by remember(group.picture) { mutableStateOf(false) }
    val showPicture = showExternalAvatars && !group.picture.isNullOrBlank() && !imageFailed
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(androidx.compose.foundation.shape.CircleShape)
                .background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center
        ) {
            if (showPicture) {
                AsyncImage(
                    model = group.picture,
                    contentDescription = stringResource(R.string.conv_avatar_of, nome),
                    contentScale = ContentScale.Crop,
                    onError = { imageFailed = true },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    nome.take(1).uppercase(),
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(
                    nome,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (isPinned) {
                        Icon(
                            Icons.Default.PushPin,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    if (isMuted) {
                        Icon(
                            Icons.Default.NotificationsOff,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    if (group.lastMessageAt > 0) {
                        Text(
                            formatTimestamp(group.lastMessageAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val cleanDraft = if (showConversationPreview) draftText?.trim()?.replace(Regex("\\s+"), " ") else null
                if (!cleanDraft.isNullOrEmpty()) {
                    val draftPrefix = stringResource(R.string.conv_draft_prefix)
                    val primaryColor = MaterialTheme.colorScheme.primary
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(color = primaryColor, fontWeight = FontWeight.Medium)) {
                                append(draftPrefix)
                            }
                            append(" ")
                            append(cleanDraft)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    val accessLabel = if (group.access == "open") {
                        stringResource(R.string.group_open)
                    } else {
                        stringResource(R.string.group_closed)
                    }
                    val subtitle = if (memberCount > 0) {
                        "${pluralStringResource(R.plurals.group_members_count, memberCount, memberCount)} · $accessLabel"
                    } else {
                        accessLabel
                    }
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (group.unreadCount > 0) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 20.dp, minHeight = 20.dp)
                            .clip(CircleShape)
                            .background(
                                if (isMuted) androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.surfaceVariant)
                                else FlectosBrand.gradient()
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (group.unreadCount > 99) "99+" else group.unreadCount.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isMuted) MaterialTheme.colorScheme.onSurfaceVariant
                            else FlectosBrand.onGradient(),
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 5.dp)
                        )
                    }
                } else if (isManualUnread) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(
                                if (isMuted) MaterialTheme.colorScheme.outline
                                else MaterialTheme.colorScheme.primary
                            ),
                    )
                }
            }
        }
    }
}

// ─── ConversationItem ─────────────────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ConversationItem(
    item: ConversationItem,
    displayName: String,
    profile: ProfileEntity?,
    isSelfChat: Boolean = false,
    showExternalAvatars: Boolean,
    showConversationPreview: Boolean,
    draftText: String? = null,
    isPinned: Boolean = false,
    isMuted: Boolean = false,
    isManualUnread: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isSelfChat) {
            SavedMessagesAvatar(size = 48.dp)
        } else {
            ProfileAvatar(
                pubkey = item.contactPubkey,
                pictureUrl = profile?.picture,
                displayName = displayName,
                size = 48.dp,
                showExternalAvatars = showExternalAvatars
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(displayName, style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (isPinned) {
                        Icon(
                            Icons.Default.PushPin,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    if (isMuted) {
                        Icon(
                            Icons.Default.NotificationsOff,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    Text(formatTimestamp(item.lastTimestamp), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // showConversationPreview = FALSE → niente anteprima, solo un placeholder
                // per mantenere l'allineamento col badge dei non letti.
                val cleanDraft = if (showConversationPreview) draftText?.trim()?.replace(Regex("\\s+"), " ") else null
                if (!cleanDraft.isNullOrEmpty()) {
                    val draftPrefix = stringResource(R.string.conv_draft_prefix)
                    val primaryColor = MaterialTheme.colorScheme.primary
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(color = primaryColor, fontWeight = FontWeight.Medium)) {
                                append(draftPrefix)
                            }
                            append(" ")
                            append(cleanDraft)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else if (item.showCallPreview && item.lastCall != null) {
                    if (showConversationPreview) {
                        val isVideo = item.lastCall.media == com.flectos.data.local.entities.CallRecordEntity.MEDIA_VIDEO
                        val isMissedIn = com.flectos.domain.calls.CallConversationPolicy.isIncomingMissed(item.lastCall)
                        val callTint = if (isMissedIn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = if (isVideo) Icons.Default.Videocam else Icons.Default.Call,
                                contentDescription = null,
                                tint = callTint,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = com.flectos.ui.chat.callHistoryLabel(item.lastCall),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isMissedIn) FontWeight.Medium else FontWeight.Normal,
                                color = callTint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                } else {
                    Text(
                        text = when {
                            !showConversationPreview -> ""
                            item.isOwn -> stringResource(R.string.conv_own_prefix, item.lastMessage)
                            else -> item.lastMessage
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (item.unreadCount > 0) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 20.dp, minHeight = 20.dp)
                            .clip(CircleShape)
                            .background(
                                if (isMuted) androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.surfaceVariant)
                                else FlectosBrand.gradient()
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (item.unreadCount > 99) "99+" else item.unreadCount.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isMuted) MaterialTheme.colorScheme.onSurfaceVariant
                            else FlectosBrand.onGradient(),
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 5.dp)
                        )
                    }
                } else if (isManualUnread) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(
                                if (isMuted) MaterialTheme.colorScheme.outline
                                else MaterialTheme.colorScheme.primary
                            ),
                    )
                }
            }
        }
    }
}

/**
 * Avatar circolare per un contatto: prova a caricare la `pictureUrl` con Coil
 * e fa fallback alle iniziali su colore derivato dalla pubkey se l'immagine
 * non c'è o non riesce a caricare. La picture URL è già stata filtrata HTTPS
 * dal ProfileRepository prima di arrivare qui.
 */
@Composable
fun ProfileAvatar(
    pubkey: String,
    pictureUrl: String?,
    displayName: String,
    size: androidx.compose.ui.unit.Dp,
    showExternalAvatars: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    var imgError by remember(pictureUrl) { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(avatarColor(pubkey))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center
    ) {
        if (pictureUrl != null && showExternalAvatars && !imgError) {
            AsyncImage(
                model = pictureUrl,
                contentDescription = stringResource(R.string.conv_avatar_of, displayName),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.size(size).clip(CircleShape),
                onError = { imgError = true }
            )
        } else {
            Text(
                displayName.take(2).uppercase(),
                // Bianco fisso: lo sfondo è un colore saturo della palette degli
                // avatar, uguale nei due temi. `onPrimary` in tema scuro è quasi
                // nero e su quei colori scendeva a 1,6:1 (audit 2026-12-05, A-UX-5).
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = if (size >= 48.dp) 16.sp else 12.sp
            )
        }
    }
}

// ─── MessageSearchResultItem ──────────────────────────────────────────────────

@Composable
internal fun MessageSearchResultItem(
    result: MessageSearchResult,
    contactName: String,
    profile: ProfileEntity?,
    isSelfChat: Boolean = false,
    showExternalAvatars: Boolean,
    query: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isSelfChat) {
            SavedMessagesAvatar(size = 40.dp)
        } else {
            ProfileAvatar(
                pubkey = result.conversationId,
                pictureUrl = profile?.picture,
                displayName = contactName,
                size = 40.dp,
                showExternalAvatars = showExternalAvatars
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(
                    contactName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    formatTimestamp(result.createdAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(2.dp))
            val displayText = com.flectos.domain.chat.SearchSnippetPolicy.searchResultText(
                content = result.content,
                mediaName = result.mediaName,
                query = query,
            )
            val snippet = highlightedSnippet(
                content = displayText,
                query = query,
                highlightColor = MaterialTheme.colorScheme.primaryContainer,
                highlightTextColor = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Text(
                snippet,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun highlightedSnippet(
    content: String,
    query: String,
    highlightColor: Color,
    highlightTextColor: Color,
    contextChars: Int = 35
): AnnotatedString {
    val lowerContent = content.lowercase()
    val lowerQuery = query.lowercase()
    val matchIdx = lowerContent.indexOf(lowerQuery)
    if (matchIdx == -1) return AnnotatedString(content.take(80))

    val start = maxOf(0, matchIdx - contextChars)
    val end = minOf(content.length, matchIdx + query.length + contextChars)
    val prefix = if (start > 0) "…" else ""
    val suffix = if (end < content.length) "…" else ""

    return buildAnnotatedString {
        append(prefix)
        append(content.substring(start, matchIdx))
        pushStyle(SpanStyle(background = highlightColor, color = highlightTextColor, fontWeight = FontWeight.SemiBold))
        append(content.substring(matchIdx, matchIdx + query.length))
        pop()
        append(content.substring(matchIdx + query.length, end))
        append(suffix)
    }
}

// ─── SavedMessagesAvatar ──────────────────────────────────────────────────────

@Composable
fun SavedMessagesAvatar(size: androidx.compose.ui.unit.Dp) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(FlectosBrand.gradient()),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Default.Bookmark,
            contentDescription = null,
            tint = FlectosBrand.onGradient(),
            modifier = Modifier.size(size * 0.52f)
        )
    }
}

// ─── Helpers ─────────────────────────────────────────────────────────────────

private fun avatarColor(pubkey: String): Color {
    val colors = listOf(0xFF6B21A8L, 0xFF7C3AEDL, 0xFF2563EBL, 0xFF059669L,
        0xFFD97706L, 0xFFDC2626L, 0xFF0891B2L, 0xFF7C2D12L)
    // Usa i primi 8 hex chars della pubkey (32 bit) come indice deterministico
    // cross-platform — evita String.hashCode() che non è stabile tra JVM versioni.
    val index = (pubkey.take(8).toLongOrNull(16) ?: 0L).mod(colors.size.toLong()).toInt()
    return Color(colors[index])
}

/**
 * Orario relativo per l'elenco, in forma compatta.
 *
 * Era l'unico punto dell'app con le unita' di misura italiane cablate
 * («5min», «3h») e una data forzata a `Locale.ITALIAN`: con l'app in inglese
 * avrebbe continuato a scrivere in italiano, ed e' il tipo di difetto che non
 * si vede finche' non lo vede un utente straniero.
 *
 * La data NON si compone a mano (GLOSSARIO §4.4: la formattano le API di
 * sistema): si chiede al sistema il formato medio per la lingua in uso, che in
 * italiano e' «5 mar 2026» e in inglese «Mar 5, 2026». La lingua si legge
 * dalla CONFIGURAZIONE delle risorse, non da `Locale.getDefault()`: la prima
 * segue la lingua scelta dall'utente per l'app, la seconda no.
 */
@Composable
internal fun formatTimestamp(epochSeconds: Long): String {
    val locale = LocalLocale.current.platformLocale
    val diff = System.currentTimeMillis() / 1000 - epochSeconds
    return when {
        diff < 60 -> stringResource(R.string.conv_now)
        diff < 3600 -> stringResource(R.string.conv_time_minutes, (diff / 60).toInt())
        diff < 86400 -> stringResource(R.string.conv_time_hours, (diff / 3600).toInt())
        else -> java.text.DateFormat
            .getDateInstance(java.text.DateFormat.MEDIUM, locale)
            .format(Date(epochSeconds * 1000))
    }
}

// ─── PendingInviteItem ────────────────────────────────────────────────────────

/**
 * Card con un invito di gruppo in attesa di consenso. TOFU visibile: dichiara
 * esplicitamente "Accettando, X sarà l'admin nella tua vista del gruppo" (parità
 * web, commit `8c6c7ae`) — l'invitante viene elevato ad admin nella member list
 * locale all'accept, quindi l'utente deve saperlo prima di cliccare.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PendingInviteItem(
    invite: PendingGroupInviteEntity,
    inviterName: String,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
    var confirming by remember { mutableStateOf(false) }
    val groupName = invite.groupName ?: stringResource(R.string.conv_group_fallback)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Avatar del gruppo (prima lettera) — coerente con GroupConversationItem.
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    groupName.take(1).uppercase(),
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    groupName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(R.string.conv_invite_from, inviterName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        if (confirming) {
            // TOFU visibile: dichiara chi diventa admin se accetti. Senza, l'utente
            // potrebbe accettare un invito di un NON-admin (vedi scenario residuo
            // "membro non-admin crafta invito" in kimi_fix.md) e scoprirlo solo
            // quando gli update del vero admin non si applicano.
            Text(
                stringResource(R.string.conv_accept_admin, inviterName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // F-44: la lista membri dichiarata nell'invito è accettata per intero,
            // ruoli admin compresi. Dirlo solo per l'invitante era una mezza
            // verità; non elenchiamo i nomi perché l'invito non li porta in forma
            // verificabile. Parità con ConversationList.tsx.
            Text(
                stringResource(R.string.conv_accept_members),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { confirming = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = { confirming = false; onDecline() }) {
                    Text(stringResource(R.string.common_decline), color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.width(8.dp))
                Button(onClick = { onAccept() }) {
                    Text(stringResource(R.string.common_accept))
                }
            }
        } else {
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { onDecline() }) {
                    Text(stringResource(R.string.common_decline), color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.width(8.dp))
                Button(onClick = { confirming = true }) {
                    Text(stringResource(R.string.common_accept))
                }
            }
        }
    }
}
