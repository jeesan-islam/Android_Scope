package com.scopeviewer

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

@Composable
fun Toggle(label: String, on: Boolean, change: () -> Unit) = FilterChip(on, change, { Text(label) })

@Composable
fun <T> Choice(title: String, value: T, options: List<T>, label: (T) -> String, pick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text("$title: ${label(value)} ▾") }
        DropdownMenu(open, { open = false }) {
            options.forEach {
                DropdownMenuItem({ Text(label(it)) }, { open = false; pick(it) })
            }
        }
    }
}
