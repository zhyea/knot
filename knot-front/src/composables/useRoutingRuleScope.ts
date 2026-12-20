import {ref, type Ref} from "vue";
import {getMySettings, saveMySettings} from "@/api/userSettings";
import {getStorageItem, hasStorageItem, setStorageItem} from "@/utils/storage";

/**
 * 路由规则列表的作用域：mine = 我创建的（归属用户是当前登录用户名），all = 全部。
 *
 * 最近一次选择同时写本地存储与 `ks_user_settings`（setting_key = `routing_rule_scope`），
 * 与 theme / locale / timezone 同机制：先按本地记忆渲染，再以服务端记录校正。
 */
export type RoutingRuleScope = "mine" | "all";

const STORAGE_KEY = "knot-routing-rule-scope";
const TOKEN_KEY = "knot_token";
export const ROUTING_RULE_SCOPE_SETTING_KEY = "routing_rule_scope";
/** 没有本地与服务端记录时的首次默认：我创建的 */
export const DEFAULT_ROUTING_RULE_SCOPE: RoutingRuleScope = "mine";

const current: Ref<RoutingRuleScope> = ref(loadStored());
let remoteLoadingPromise: Promise<boolean> | null = null;
/** 本次会话内用户主动切换的次数：用于防止在途的远程读取覆盖刚做出的新选择 */
let localRevision = 0;

function normalizeScope(value: unknown): RoutingRuleScope | null {
  return value === "mine" || value === "all" ? value : null;
}

function loadStored(): RoutingRuleScope {
  return normalizeScope(getStorageItem(STORAGE_KEY)) ?? DEFAULT_ROUTING_RULE_SCOPE;
}

function hasToken(): boolean {
  return hasStorageItem(TOKEN_KEY);
}

/**
 * 拉取服务端记住的作用域并应用到当前状态。
 *
 * @returns 远程值是否改变了当前作用域（调用方据此决定是否重查列表）
 */
export async function loadRoutingRuleScopePreference(): Promise<boolean> {
  if (!hasToken()) {
    return false;
  }
  if (remoteLoadingPromise) {
    return remoteLoadingPromise;
  }
  remoteLoadingPromise = doLoadScopePreference();
  try {
    return await remoteLoadingPromise;
  } finally {
    remoteLoadingPromise = null;
  }
}

async function doLoadScopePreference(): Promise<boolean> {
  const revisionAtStart = localRevision;
  try {
    const settings = await getMySettings({silentError: true, skipIdleTouch: true});
    const remote = normalizeScope(settings?.[ROUTING_RULE_SCOPE_SETTING_KEY]);
    if (remote === null || revisionAtStart !== localRevision) {
      return false;
    }
    const changed = remote !== current.value;
    current.value = remote;
    setStorageItem(STORAGE_KEY, remote);
    return changed;
  } catch {
    // 远程读取失败时沿用本地记忆
    return false;
  }
}

/** 切换并记住作用域：本地立即生效，登录态下同步写入服务端个人设置 */
export async function setRoutingRuleScope(scope: RoutingRuleScope): Promise<void> {
  const next = normalizeScope(scope) ?? DEFAULT_ROUTING_RULE_SCOPE;
  current.value = next;
  localRevision += 1;
  setStorageItem(STORAGE_KEY, next);
  if (!hasToken()) {
    return;
  }
  try {
    await saveMySettings({[ROUTING_RULE_SCOPE_SETTING_KEY]: next}, {silentError: true, skipIdleTouch: true});
  } catch {
    // 远程保存失败时保留本地记忆
  }
}

export function useRoutingRuleScope() {
  return {
    scope: current,
    setScope: setRoutingRuleScope,
    loadScopePreference: loadRoutingRuleScopePreference
  };
}
