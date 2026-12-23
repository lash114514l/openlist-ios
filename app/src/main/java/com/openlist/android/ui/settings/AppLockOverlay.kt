package com.openlist.android.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.service.AppLockManager
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.LocalOpenListColors

@Composable
fun AppLockOverlay(
    appLockManager: AppLockManager,
    onRequestBiometric: () -> Unit,
) {
    val isLocked by appLockManager.isLocked.collectAsState()
    val isPrivacyShieldActive by appLockManager.isPrivacyShieldActive.collectAsState()
    val isAuthenticating by appLockManager.isAuthenticating.collectAsState()
    val authError by appLockManager.authError.collectAsState()

    val visible = isLocked || isPrivacyShieldActive
    val colors = LocalOpenListColors.current

    // Prevent system back button from dismissing the lock or privacy shield overlay.
    BackHandler(enabled = visible) {
        // Intentionally consumed
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
            contentAlignment = Alignment.Center,
        ) {
            AmbientGlassBackground()

            // Frosted opaque veil ensuring underlying sheets/players/encrypted thumbnails cannot bleed through
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        colors.groupedBackground.copy(alpha = if (colors.isDark) 0.90f else 0.88f),
                    ),
            )

            if (isLocked) {
                GlassCard(
                    modifier = Modifier
                        .padding(horizontal = 28.dp)
                        .widthIn(max = 380.dp)
                        .fillMaxWidth(),
                    cornerRadius = 24.dp,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 30.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(76.dp)
                                .clip(RoundedCornerShape(22.dp))
                                .background(
                                    Brush.linearGradient(
                                        colors = listOf(colors.brandAccent, colors.accent),
                                    ),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = "OpenList 已锁定",
                                tint = Color.White,
                                modifier = Modifier.size(38.dp),
                            )
                        }

                        Text(
                            text = "OpenList 已锁定",
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = colors.label,
                            textAlign = TextAlign.Center,
                        )

                        Text(
                            text = "请验证生物识别或设备锁屏密码，以继续访问您的云盘与加密内容。",
                            style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                            color = colors.secondaryLabel,
                            textAlign = TextAlign.Center,
                        )

                        if (!authError.isNullOrBlank()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(colors.danger.copy(alpha = if (colors.isDark) 0.22f else 0.12f))
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Warning,
                                    contentDescription = null,
                                    tint = colors.danger,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = authError ?: "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.danger,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(4.dp))

                        Button(
                            onClick = {
                                appLockManager.clearError()
                                onRequestBiometric()
                            },
                            enabled = !isAuthenticating,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = Color.White,
                            ),
                        ) {
                            if (isAuthenticating) {
                                CircularProgressIndicator(
                                    color = Color.White,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "正在验证身份…",
                                    fontWeight = FontWeight.SemiBold,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Fingerprint,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "使用生物识别 / 密码解锁",
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            } else if (isPrivacyShieldActive) {
                // Clean privacy veil when switcher snapshot protection is active without full app lock
                GlassCard(
                    modifier = Modifier
                        .padding(horizontal = 36.dp)
                        .widthIn(max = 320.dp)
                        .fillMaxWidth(),
                    cornerRadius = 22.dp,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(colors.success.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Shield,
                                contentDescription = "隐私保护已启用",
                                tint = colors.success,
                                modifier = Modifier.size(34.dp),
                            )
                        }

                        Text(
                            text = "隐私保护已启用",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = colors.label,
                            textAlign = TextAlign.Center,
                        )

                        Text(
                            text = "已自动遮罩敏感与加密盘内容",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.secondaryLabel,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}
