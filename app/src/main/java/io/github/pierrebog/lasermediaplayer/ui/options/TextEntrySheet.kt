package io.github.pierrebog.lasermediaplayer.ui.options

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.pierrebog.lasermediaplayer.ui.FormFactor
import io.github.pierrebog.lasermediaplayer.ui.home.SheetFrame
import io.github.pierrebog.lasermediaplayer.ui.theme.BodyFamily
import io.github.pierrebog.lasermediaplayer.ui.theme.LaserColors
import io.github.pierrebog.lasermediaplayer.ui.theme.keyNavigation

/** FireDVD: one text setting, typed with the TV's keyboard (opens on OK). */
@Composable
fun BoxScope.TextEntrySheet(
    title: String,
    current: String,
    form: FormFactor,
    hint: String? = null,
    password: Boolean = false,
    number: Boolean = false,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(current) }
    val field = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
    val save = { if (text.isNotBlank()) onSave(text) }
    val tv = form == FormFactor.TV

    SheetFrame(title, form, 520.dp, onDismiss) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = if (number) it.filter(Char::isDigit).take(5) else it },
            label = { Text(title) },
            singleLine = true,
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                keyboardType = when {
                    password -> KeyboardType.Password
                    number -> KeyboardType.Number
                    else -> KeyboardType.Uri
                },
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { save() }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = LaserColors.Text,
                unfocusedTextColor = LaserColors.Text,
                focusedBorderColor = LaserColors.Accent,
                unfocusedBorderColor = LaserColors.Border,
                focusedLabelColor = LaserColors.Accent,
                unfocusedLabelColor = LaserColors.Muted,
                cursorColor = LaserColors.Accent,
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
            ),
            modifier = Modifier.fillMaxWidth().focusRequester(field),
        )
        if (hint != null)
            Text(hint, color = LaserColors.Muted, fontFamily = BodyFamily, fontSize = 14.sp, lineHeight = 20.sp)
        EntryButton("Save", enabled = text.isNotBlank(), onClick = save)
        Box(Modifier.height(if (tv) 0.dp else 16.dp))
    }
}

@Composable
private fun EntryButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(10.dp)
    val filled = focused || !keyNavigation()
    val background = if (filled) LaserColors.Text else LaserColors.Surface
    val content = if (filled) LaserColors.Background else LaserColors.Text
    Box(
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(shape)
            .background(if (enabled) background else background.copy(alpha = 0.4f))
            .border(1.dp, if (filled) Color.Transparent else LaserColors.Border, shape)
            .clickable(enabled = enabled, interactionSource = interaction, indication = null,
                       role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = content, fontFamily = BodyFamily, fontSize = 17.sp,
             fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
