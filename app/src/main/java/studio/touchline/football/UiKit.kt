package studio.touchline.football

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Shared buttons for the menu and the Compose games. One rule: a filled lime button is the single thing to do next,
 * an outlined button is an alternative, and a red outline leaves, declines or cancels. Every one is at least 48 dp tall.
 */

private val ButtonShape = RoundedCornerShape(16.dp)

/** The one main action on a screen. */
@Composable
internal fun PrimaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = null,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = ButtonShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            disabledContainerColor = MaterialTheme.colorScheme.surface,
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .6f),
        ),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
        modifier = modifier.fillMaxWidth().heightIn(min = 60.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, fontWeight = FontWeight.Black, fontSize = 18.sp)
                if (hint != null) Text(hint, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
            Text("→", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** An alternative action. With [danger] it is drawn in the error colour: leave, decline, cancel. */
@Composable
internal fun OutlineButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = null,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    val tone = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val content = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = ButtonShape,
        border = BorderStroke(1.5.dp, if (enabled) tone.copy(alpha = .75f) else MaterialTheme.colorScheme.outline.copy(alpha = .4f)),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = content,
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .5f),
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        modifier = modifier.heightIn(min = 52.dp),
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, fontWeight = FontWeight.Bold, fontSize = 16.sp, textAlign = TextAlign.Center)
            if (hint != null) Text(hint, fontSize = 12.sp, textAlign = TextAlign.Center,
                color = if (enabled && !danger) MaterialTheme.colorScheme.onSurfaceVariant else content.copy(alpha = .8f))
        }
    }
}

/** A compact pill for Back, Settings and Pause in a screen's top row. */
@Composable
internal fun NavButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onBackground),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        modifier = modifier.heightIn(min = 44.dp),
    ) { Text(label, fontWeight = FontWeight.Bold, fontSize = 14.sp) }
}

/** One option in a row of choices. Selected is filled and outlined in lime, so it never relies on colour alone: it also has a tick. */
@Composable
internal fun ChoiceTile(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    sub: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier.heightIn(min = 52.dp).clip(shape)
            .background(if (selected) scheme.primaryContainer else scheme.surface)
            .border(if (selected) 2.dp else 1.dp, if (selected) scheme.primary else scheme.outline.copy(alpha = .6f), shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(if (selected) "✓ $label" else label, fontWeight = if (selected) FontWeight.Black else FontWeight.SemiBold,
            fontSize = 15.sp, textAlign = TextAlign.Center,
            color = if (selected) scheme.onPrimaryContainer else scheme.onSurface)
        if (sub != null) Text(sub, fontSize = 11.sp, textAlign = TextAlign.Center,
            color = if (selected) scheme.onPrimaryContainer.copy(alpha = .85f) else scheme.onSurfaceVariant)
    }
}

/** A small caps label above a group of controls. */
@Composable
internal fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), modifier = modifier.fillMaxWidth().padding(top = 2.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold,
        fontSize = 12.sp, letterSpacing = 1.6.sp)
}
