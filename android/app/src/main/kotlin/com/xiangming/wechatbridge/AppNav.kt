package com.xiangming.wechatbridge

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.xiangming.wechatbridge.receive.DeliverLaunch
import com.xiangming.wechatbridge.ui.collection.CollectionScreen
import com.xiangming.wechatbridge.ui.deliver.DeliverScreen
import com.xiangming.wechatbridge.ui.detail.DetailScreen
import com.xiangming.wechatbridge.ui.onboarding.OnboardingScreen
import com.xiangming.wechatbridge.ui.relay.RelayScreen
import com.xiangming.wechatbridge.ui.scenes.ScenesScreen
import com.xiangming.wechatbridge.ui.settings.SettingsScreen
import com.xiangming.wechatbridge.ui.settings.TargetsScreen
import com.xiangming.wechatbridge.ui.theme.AppIcons
import com.xiangming.wechatbridge.ui.theme.AppMotion
import com.xiangming.wechatbridge.ui.theme.BridgeBottomBarScrim
import com.xiangming.wechatbridge.ui.theme.BridgeGlassSurface
import com.xiangming.wechatbridge.ui.theme.LocalAppColors
import com.xiangming.wechatbridge.ui.theme.pressScale

/**
 * 全部路由与底部 3 Tab 导航壳。
 */
object Routes {
    const val RELAY = "relay"
    const val DETAIL = "detail/{batchId}"
    const val DELIVER = "deliver/{batchIds}"
    const val SCENES = "scenes"
    const val SETTINGS = "settings"
    const val TARGETS = "settings/targets"
    const val ONBOARDING = "onboarding"
    const val COLLECTION = "collection/{id}"

    const val ARG_BATCH_ID = "batchId"
    const val ARG_BATCH_IDS = "batchIds"
    const val ARG_COLLECTION_ID = "id"

    /** 批次 ID 是 UUID，不含逗号，用逗号连接多个。 */
    private const val ID_SEPARATOR = ","

    fun detail(batchId: String) = "detail/$batchId"
    fun deliver(batchIds: List<String>) = "deliver/" + batchIds.joinToString(ID_SEPARATOR)
    fun collection(id: String) = "collection/$id"

    fun parseBatchIds(raw: String?): List<String> =
        raw.orEmpty().split(ID_SEPARATOR).filter { it.isNotBlank() }
}

private val TopLevelRoutes = setOf(Routes.RELAY, Routes.SCENES, Routes.SETTINGS)

private data class BottomTabItem(
    val route: String,
    @param:StringRes val labelRes: Int,
    val icon: ImageVector,
)

private val BottomTabs = listOf(
    BottomTabItem(Routes.RELAY, R.string.nav_relay, AppIcons.NavRelay),
    BottomTabItem(Routes.SCENES, R.string.nav_scenes, AppIcons.NavScenes),
    BottomTabItem(Routes.SETTINGS, R.string.nav_settings, AppIcons.NavSettings),
)

/**
 * The target the delivery panel should preselect when it was opened by
 * 「投给上次目标」 (a [DeliverLaunch]); null otherwise. Provided around
 * `DeliverScreen`, which passes it to `DeliverViewModel.create(initialTargetId = ...)`.
 */
val LocalInitialTargetId = staticCompositionLocalOf<String?> { null }

/** Key in the deliver entry's SavedStateHandle, so the preselection survives recreation. */
private const val INITIAL_TARGET_KEY = "initialTargetId"

@Composable
fun AppNav(
    container: AppContainer,
    navController: NavHostController = rememberNavController(),
    startDestination: String = Routes.RELAY,
    /** Open the delivery panel on arrival (receipt 「投给上次目标」); [onLaunchConsumed] then clears it. */
    launch: DeliverLaunch? = null,
    onLaunchConsumed: () -> Unit = {},
) {
    if (launch != null) {
        LaunchedEffect(launch) {
            navController.navigate(Routes.deliver(launch.batchIds)) { launchSingleTop = true }
            navController.currentBackStackEntry?.savedStateHandle?.set(INITIAL_TARGET_KEY, launch.targetId)
            onLaunchConsumed()
        }
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showBottomBar = currentRoute in TopLevelRoutes

    val entries by container.relayStore.entries.collectAsStateWithLifecycle()
    val undeliveredCount = remember(entries) { entries.count { !it.isDelivered } }

    fun switchTab(route: String) {
        if (navController.currentDestination?.route == route) return
        if (route == Routes.RELAY) {
            if (navController.popBackStack(Routes.RELAY, inclusive = false)) return
            navController.navigate(Routes.RELAY) {
                launchSingleTop = true
            }
            return
        }
        navController.navigate(route) {
            popUpTo(Routes.RELAY) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = Modifier.fillMaxSize(),
        ) {
            composable(
                route = Routes.RELAY,
                enterTransition = { topLevelEnter() },
                exitTransition = { topLevelExit() },
                popEnterTransition = { topLevelPopEnter() },
                popExitTransition = { topLevelPopExit() },
            ) {
                RelayScreen(
                    onOpenBatch = { navController.navigate(Routes.detail(it)) },
                    onDeliver = { navController.navigate(Routes.deliver(it)) },
                    onOpenCollection = { navController.navigate(Routes.collection(it)) },
                    onOpenScenes = { switchTab(Routes.SCENES) },
                    onOpenSettings = { switchTab(Routes.SETTINGS) },
                )
            }
            composable(
                route = Routes.DETAIL,
                arguments = listOf(navArgument(Routes.ARG_BATCH_ID) { type = NavType.StringType }),
                enterTransition = { AppMotion.pushEnter },
                exitTransition = {
                    if (targetState.destination.route == Routes.DELIVER) ExitTransition.None else AppMotion.pushExit
                },
                popEnterTransition = {
                    if (initialState.destination.route == Routes.DELIVER) EnterTransition.None else AppMotion.popEnter
                },
                popExitTransition = { AppMotion.popExit },
            ) { entry ->
                DetailScreen(
                    batchId = entry.arguments?.getString(Routes.ARG_BATCH_ID).orEmpty(),
                    onBack = { navController.popBackStack() },
                    onDeliver = { navController.navigate(Routes.deliver(listOf(it))) },
                )
            }
            composable(
                route = Routes.DELIVER,
                arguments = listOf(navArgument(Routes.ARG_BATCH_IDS) { type = NavType.StringType }),
                enterTransition = { AppMotion.sheetEnter },
                exitTransition = { AppMotion.sheetExit },
                popEnterTransition = { AppMotion.sheetEnter },
                popExitTransition = { AppMotion.sheetExit },
            ) { entry ->
                CompositionLocalProvider(
                    LocalInitialTargetId provides entry.savedStateHandle.get<String>(INITIAL_TARGET_KEY),
                ) {
                    DeliverScreen(
                        batchIds = Routes.parseBatchIds(entry.arguments?.getString(Routes.ARG_BATCH_IDS)),
                        onBack = { navController.popBackStack() },
                        onDone = { navController.popBackStack(Routes.RELAY, inclusive = false) },
                    )
                }
            }
            composable(
                route = Routes.SCENES,
                enterTransition = { topLevelEnter() },
                exitTransition = { topLevelExit() },
                popEnterTransition = { topLevelPopEnter() },
                popExitTransition = { topLevelPopExit() },
            ) {
                ScenesScreen(onBack = { switchTab(Routes.RELAY) })
            }
            composable(
                route = Routes.SETTINGS,
                enterTransition = { topLevelEnter() },
                exitTransition = { topLevelExit() },
                popEnterTransition = { topLevelPopEnter() },
                popExitTransition = { topLevelPopExit() },
            ) {
                SettingsScreen(
                    onBack = { switchTab(Routes.RELAY) },
                    onOpenScenes = { switchTab(Routes.SCENES) },
                    onOpenOnboarding = { navController.navigate(Routes.ONBOARDING) },
                    onOpenTargets = { navController.navigate(Routes.TARGETS) },
                )
            }
            composable(
                route = Routes.TARGETS,
                enterTransition = { AppMotion.pushEnter },
                exitTransition = { AppMotion.pushExit },
                popEnterTransition = { AppMotion.popEnter },
                popExitTransition = { AppMotion.popExit },
            ) {
                TargetsScreen(onBack = { navController.popBackStack() })
            }
            composable(
                route = Routes.ONBOARDING,
                enterTransition = { AppMotion.pushEnter },
                exitTransition = { AppMotion.pushExit },
                popEnterTransition = { AppMotion.popEnter },
                popExitTransition = { AppMotion.popExit },
            ) {
                OnboardingScreen(
                    onFinish = {
                        // 从设置里重开的引导：回到设置；首装的引导：换成中转站。
                        if (navController.previousBackStackEntry != null) {
                            navController.popBackStack()
                            return@OnboardingScreen
                        }
                        navController.navigate(Routes.RELAY) {
                            popUpTo(Routes.ONBOARDING) { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                )
            }
            composable(
                route = Routes.COLLECTION,
                arguments = listOf(navArgument(Routes.ARG_COLLECTION_ID) { type = NavType.StringType }),
                enterTransition = { AppMotion.pushEnter },
                exitTransition = {
                    if (targetState.destination.route == Routes.DELIVER) ExitTransition.None else AppMotion.pushExit
                },
                popEnterTransition = {
                    if (initialState.destination.route == Routes.DELIVER) EnterTransition.None else AppMotion.popEnter
                },
                popExitTransition = { AppMotion.popExit },
            ) { entry ->
                CollectionScreen(
                    collectionId = entry.arguments?.getString(Routes.ARG_COLLECTION_ID).orEmpty(),
                    onBack = { navController.popBackStack() },
                    onDeliver = { navController.navigate(Routes.deliver(it)) },
                )
            }
        }

        if (showBottomBar) {
            val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            BridgeBottomBarScrim(
                height = 100.dp + navBottom,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
        AnimatedVisibility(
            visible = showBottomBar,
            enter = slideInVertically(tween(AppMotion.PAGE_SLIDE_MS)) { it } + fadeIn(tween(150)),
            exit = slideOutVertically(tween(200)) { it } + fadeOut(tween(120)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 10.dp),
        ) {
            AppBottomBar(
                currentRoute = currentRoute,
                undeliveredCount = undeliveredCount,
                onSelect = { switchTab(it) },
            )
        }
    }
}

private fun AnimatedContentTransitionScope<NavBackStackEntry>.topLevelEnter(): EnterTransition =
    if (initialState.destination.route in TopLevelRoutes) AppMotion.tabEnter else AppMotion.popEnter

private fun AnimatedContentTransitionScope<NavBackStackEntry>.topLevelExit(): ExitTransition =
    when (targetState.destination.route) {
        in TopLevelRoutes -> AppMotion.tabExit
        Routes.DELIVER -> ExitTransition.None
        else -> AppMotion.pushExit
    }

private fun AnimatedContentTransitionScope<NavBackStackEntry>.topLevelPopEnter(): EnterTransition =
    when (initialState.destination.route) {
        in TopLevelRoutes -> AppMotion.tabEnter
        Routes.DELIVER -> EnterTransition.None
        else -> AppMotion.popEnter
    }

private fun AnimatedContentTransitionScope<NavBackStackEntry>.topLevelPopExit(): ExitTransition =
    if (targetState.destination.route in TopLevelRoutes) AppMotion.tabExit else AppMotion.popExit

@Composable
private fun AppBottomBar(
    currentRoute: String?,
    undeliveredCount: Int,
    onSelect: (String) -> Unit,
) {
    BridgeGlassSurface(
        shape = CircleShape,
        shadowElevation = 14.dp,
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (tab in BottomTabs) {
                val isSelected = currentRoute == tab.route
                val badgeCount = if (tab.route == Routes.RELAY) undeliveredCount else 0
                BottomTabButton(
                    tab = tab,
                    selected = isSelected,
                    badgeCount = badgeCount,
                    onClick = { onSelect(tab.route) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun BottomTabButton(
    tab: BottomTabItem,
    selected: Boolean,
    badgeCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val appColors = LocalAppColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val contentColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else appColors.onSurfaceMuted,
        animationSpec = tween(160),
        label = "tabColor",
    )
    val pillWidth by animateDpAsState(
        targetValue = if (selected) 56.dp else 20.dp,
        animationSpec = AppMotion.snappySpring(),
        label = "tabPillWidth",
    )
    val pillAlpha by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(150),
        label = "tabPillAlpha",
    )
    val label = stringResource(tab.labelRes)

    Column(
        modifier = modifier
            .fillMaxHeight()
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            )
            .semantics { this.selected = selected }
            .pressScale(interactionSource, targetScale = 0.94f),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier.height(30.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .width(pillWidth)
                    .height(30.dp)
                    .alpha(pillAlpha)
                    .clip(CircleShape)
                    .background(appColors.primarySoft),
            )
            Icon(
                imageVector = tab.icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(21.dp),
            )
            androidx.compose.animation.AnimatedVisibility(
                visible = badgeCount > 0,
                enter = scaleIn(AppMotion.playfulSpring()) + fadeIn(tween(120)),
                exit = scaleOut(tween(120)) + fadeOut(tween(120)),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 12.dp, y = (-2).dp),
            ) {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                        color = MaterialTheme.colorScheme.onPrimary,
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = contentColor,
            maxLines = 1,
        )
    }
}
