package it.farnararo.confluo.ui.contacts

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.farnararo.confluo.model.ChatRoomSummary
import it.farnararo.confluo.ui.components.AvatarWithNetworkBadge
import it.farnararo.confluo.ui.components.NetworkPill
import it.farnararo.confluo.ui.theme.ConfluoError
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoSurfaceElevated
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary

@Composable
fun LinkedRoomRow(
    room: ChatRoomSummary,
    isCurrent: Boolean,
    onClick: () -> Unit,
    onUnlink: () -> Unit,
    onLoadAvatar: suspend (String) -> ByteArray?,
) {
    val highlight = if (isCurrent) ConfluoSurfaceElevated else Color.Transparent
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(highlight)
            .clickable(enabled = !isCurrent, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        AvatarWithNetworkBadge(
            name = room.displayName,
            network = room.network,
            avatarUrl = room.avatarUrl,
            size = 40.dp,
            onLoadAvatar = onLoadAvatar,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = room.displayName,
                color = ConfluoTextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                maxLines = 1,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                NetworkPill(network = room.network)
                if (isCurrent) {
                    Text(
                        text = "  Questa chat",
                        color = ConfluoPrimary,
                        fontSize = 11.sp,
                    )
                }
            }
        }
        TextButton(onClick = onUnlink) {
            Text("Scollega", color = ConfluoError)
        }
    }
}

@Composable
fun SuggestedRoomRow(
    room: ChatRoomSummary,
    onLink: () -> Unit,
    onLoadAvatar: suspend (String) -> ByteArray?,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onLink)
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        AvatarWithNetworkBadge(
            name = room.displayName,
            network = room.network,
            avatarUrl = room.avatarUrl,
            size = 40.dp,
            onLoadAvatar = onLoadAvatar,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = room.displayName,
                color = ConfluoTextPrimary,
                fontSize = 15.sp,
                maxLines = 1,
            )
            NetworkPill(network = room.network)
        }
        Text("Collega", color = ConfluoPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
    }
}

@Composable
fun UnavailableRoomRow(onUnlink: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
    ) {
        Text(
            text = "Chat non più disponibile",
            color = ConfluoTextSecondary,
            fontSize = 14.sp,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onUnlink) {
            Text("Scollega", color = ConfluoError)
        }
    }
}
