package dev.n2k02.nshield
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

@Composable internal fun InfoCard(icon:ImageVector,title:String,description:String){
    Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(24.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.primaryContainer)){
        Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Icon(icon,null,Modifier.size(30.dp))
            Text(title,style=MaterialTheme.typography.titleLarge)
            Text(description,style=MaterialTheme.typography.bodyMedium)
        }
    }
}
@Composable internal fun StatusTile(title:String,description:String,ok:Boolean){
    ListItem(headlineContent={Text(title)},supportingContent={Text(description)},leadingContent={Icon(if(ok)Icons.Rounded.CheckCircle else Icons.Rounded.Info,null,tint=if(ok)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)},colors=ListItemDefaults.colors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow))
}
