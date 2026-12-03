package com.example.spatialphoto.ui.capture.components

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.CircularProgressIndicator
import com.pico.spatial.ui.design.Icon
import com.pico.spatial.ui.design.IconButton
import com.pico.spatial.ui.design.IconButtonDefaults
import com.pico.spatial.ui.design.icons.PicoIcons
import com.pico.spatial.ui.design.icons.outlined.Ellipsis

// An opaque neutral face keeps the same appearance on glass and on a photograph.
@Composable
internal fun galleryButtonColors() = ButtonDefaults.buttonColors(
    containerColor = Color.DarkGray,
    contentColor = PicoTheme.colorScheme.labelPrimaryLight,
)

@Composable
internal fun PhotoOptionsButton(description: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        colors = galleryButtonColors(),
        modifier = Modifier.size(48.dp),
        size = IconButtonDefaults.iconButtonSize(48.dp),
    ) {
        if (enabled) {
            Icon(PicoIcons.Outlined.Ellipsis, description, Modifier.size(20.dp))
        } else {
            CircularProgressIndicator(Modifier.size(24.dp))
        }
    }
}
