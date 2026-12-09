/**
 * dsh-tool-phone —— 让 DSH 直接操作这台手机。
 *
 * 内核跑在 PRoot 里，碰不到 Android 屏幕；这里把工具调用 POST 到 App 的本地桥
 * （127.0.0.1:${DFZ_PHONE_PORT}），由 PhoneServer → PhoneAgent → 无障碍服务执行。
 */

import { defineTool } from "@deepseek-ai/dsh-tools";

export const name = "tool-phone";
export const inject = ["tools"];

const PORT = Number(process.env.DFZ_PHONE_PORT || 0);
const TOKEN = process.env.DFZ_PHONE_TOKEN || "";

const OUT = {
  schema: {
    type: "object",
    additionalProperties: false,
    properties: { text: { type: "string", required: true } },
  },
  render: (_args, value) => [{ type: "text", text: value.text }],
};

async function call(method, args) {
  if (!PORT) throw new Error("手机桥没起来：App 侧 PhoneServer 未启动（DFZ_PHONE_PORT 为空）");
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), 90000);
  try {
    const res = await fetch("http://127.0.0.1:" + PORT + "/call", {
      method: "POST",
      headers: { "content-type": "application/json", "x-dfz-token": TOKEN },
      body: JSON.stringify({ method, args: args || {} }),
      signal: ctrl.signal,
    });
    const j = await res.json();
    if (!j || j.ok !== true) throw new Error((j && j.err) || "桥返回错误");
    return j.data || {};
  } catch (e) {
    if (e && e.name === "AbortError") throw new Error("手机桥超时（操作超过 90 秒）");
    throw e;
  } finally {
    clearTimeout(timer);
  }
}

function brief(d) {
  if (!d || d.ok !== true) return "失败：" + ((d && d.err) || "未知错误");
  if (d.hint) return "完成，但：" + d.hint;
  const s = JSON.stringify(d);
  return s.length > 1200 ? s.slice(0, 1200) + "…" : s;
}

function fmtScreen(d) {
  if (!d || d.ok !== true) return "看屏失败：" + ((d && d.err) || "未知错误");
  const size = Array.isArray(d.size) ? d.size[0] + "×" + d.size[1] : "?";
  const head =
    "界面：" + (d.pkg || "?") + " / " + (d.win || "?") + "（屏 " + size + (d.kb ? "，键盘开着" : "") + "）";
  const nodes = Array.isArray(d.nodes) ? d.nodes : [];
  if (!nodes.length) return head + "\n（这一屏没读到文字控件，可试 phone_press back 或稍等再 look）";
  const lines = [head];
  for (const n of nodes) {
    const f = [];
    if (n.tap) f.push("可点");
    if (n.input) f.push("可输入");
    if (n.scroll) f.push("可滑");
    if (n.focus) f.push("焦点");
    if (n.vis === 0) f.push("被遮挡");
    const label = n.text ? "「" + n.text + "」" : n.desc ? "(" + n.desc + ")" : "";
    let pos = "";
    if (Array.isArray(n.box)) {
      pos = " @" + Math.round((n.box[0] + n.box[2]) / 2) + "," + Math.round((n.box[1] + n.box[3]) / 2);
    }
    lines.push(
      n.i + "·k=" + n.k + " " + n.cls + (label ? " " + label : "") + pos + (f.length ? " [" + f.join(",") + "]" : "")
    );
  }
  return lines.join("\n");
}

function make(toolName, description, parameters, run) {
  return defineTool({
    name: toolName,
    description,
    parameters,
    output: OUT,
    execute: async (args) => ({ text: String(await run(args || {})) }),
    presentCall: (args) => ({ card: "generic", title: toolName, kind: "other", rawInput: args || {} }),
  });
}

const LOOK_NOTE = " 这台手机的真实屏幕（不是 rootfs）。";

export async function apply(ctx) {
  try {
    console.log("[dsh-tool-phone] apply: bridge=" + (PORT || "none") + ", 12 tools");
  } catch (e) {}
  ctx.tools.register(
    make(
      "phone_look",
      "看这台 Android 手机当前的屏幕：返回当前应用、窗口和可操作控件清单（每个控件带稳定键 k、文字、类名、坐标中心、可点/可输入/可滑标记）。" +
        LOOK_NOTE +
        " 做任何操作前先 look 一次；操作后再 look 确认结果。",
      { cap: { type: "integer", description: "最多返回多少个控件，默认 90" } },
      async (a) => fmtScreen(await call("observe", { cap: a.cap || 90 }))
    )
  );

  ctx.tools.register(
    make(
      "phone_tap",
      "点这台手机的屏幕。优先给 k（phone_look 返回的稳定键，最稳）；也可以给 text 按看到的文字模糊点；实在没有控件就用 x/y 坐标。" +
        LOOK_NOTE,
      {
        k: { type: "string", description: "phone_look 返回的稳定键，如 k=n12" },
        text: { type: "string", description: "界面上看到的文字或描述，模糊匹配" },
        x: { type: "integer", description: "绝对 x 坐标（像素）" },
        y: { type: "integer", description: "绝对 y 坐标（像素）" },
      },
      async (a) => {
        if (a.k || a.text) return brief(await call("click_key", { k: a.k || "", text: a.text || "" }));
        if (a.x != null && a.y != null) return brief(await call("tap", { x: a.x, y: a.y }));
        return "要给出 k、text 或 x/y 之一";
      }
    )
  );

  ctx.tools.register(
    make(
      "phone_type",
      "往手机输入框里写字（会唤醒输入法）。给出 text 要写的内容；k 或 target 指定哪个输入框（k 用 phone_look 的键，target 用输入框提示文字），都不给就写进当前焦点框；clear=true 先清空。" +
        LOOK_NOTE,
      {
        text: { type: "string", required: true, description: "要输入的文字" },
        k: { type: "string", description: "目标输入框的稳定键" },
        target: { type: "string", description: "目标输入框的提示文字/标签" },
        clear: { type: "boolean", description: "先清空原有内容" },
      },
      async (a) => brief(await call("input", { text: a.text, k: a.k || "", target: a.target || "", clear: !!a.clear }))
    )
  );

  ctx.tools.register(
    make(
      "phone_scroll",
      "在手机当前界面翻页/滚动。dir=up 表示往下看更多内容（手指上滑），down/left/right 同理，dist 是屏高比例 0.1~1（默认 0.65）。" +
        LOOK_NOTE,
      {
        dir: { type: "string", required: true, enum: ["up", "down", "left", "right"], description: "滚动方向" },
        dist: { type: "number", description: "滚动距离占屏比例，默认 0.65" },
      },
      async (a) => brief(await call("scroll", { dir: a.dir, dist: a.dist || 0.65 }))
    )
  );

  ctx.tools.register(
    make(
      "phone_press",
      "按手机系统键：back（返回上一层）、home（回桌面）、recents（最近任务）、notifications（通知栏）、enter（回车/搜索）、delete（退格）、wake（点亮屏幕）、lock（锁屏）。" +
        LOOK_NOTE,
      { name: { type: "string", required: true, description: "要按的键名" } },
      async (a) => brief(await call("key", { name: a.name }))
    )
  );

  ctx.tools.register(
    make(
      "phone_open",
      "在手机上打开一个应用（按中文名或包名，模糊匹配）或一个网址（会交给系统浏览器/对应 App）。" +
        LOOK_NOTE,
      {
        app: { type: "string", description: "应用名或包名，如「设置」「微信」「com.android.settings」" },
        url: { type: "string", description: "要打开的网址" },
      },
      async (a) => {
        if (a.url) return brief(await call("url", { url: a.url }));
        if (!a.app) return "要给 app 或 url";
        const d = await call("open", { name: a.app, wait: true });
        if (d && d.ok && d.name) {
          return "已打开「" + d.name + "」（" + d.pkg + "）" + (d.front ? "，已切到前台" : "，但前台还没切过来");
        }
        return brief(d);
      }
    )
  );

  ctx.tools.register(
    make(
      "phone_apps",
      "列出手机上已安装的应用（名称 + 包名），可给 q 按关键词过滤。不确定应用叫什么时先查这个。",
      { q: { type: "string", description: "关键词，如「设置」「mail」" } },
      async (a) => {
        const d = await call("apps", { q: a.q || "" });
        if (!d || d.ok !== true) return brief(d);
        const list = Array.isArray(d.apps) ? d.apps : [];
        if (!list.length) return "没找到匹配的应用";
        return list.map((x) => x.name + "  " + x.pkg).join("\n");
      }
    )
  );

  ctx.tools.register(
    make(
      "phone_notifs",
      "读手机最近的通知（短信、微信、验证码都在这里）。kw 可过滤关键词，如「验证码」或应用名。",
      {
        kw: { type: "string", description: "关键词过滤" },
        max: { type: "integer", description: "最多几条，默认 8" },
      },
      async (a) => {
        const d = await call("notifs", { kw: a.kw || "", max: a.max || 8 });
        if (!d || d.ok !== true) return brief(d);
        const list = Array.isArray(d.list) ? d.list : [];
        if (!list.length) return d.ready ? "没有符合条件的通知" : "通知读取权限还没开（可在手机页面点「开通知」）";
        return list
          .map((n) => `[${n.app || n.pkg || "?"}] ${n.title || ""} ${n.text || ""}`.trim())
          .join("\n");
      }
    )
  );

  ctx.tools.register(
    make(
      "phone_wait",
      "等手机界面出现目标再继续（比死等准）：any_of 里任一文字出现就算成功；none_of 里全部消失才算成功；stable=true 还要求画面静止。超时会返回失败和最后一屏。" +
        LOOK_NOTE,
      {
        any_of: { type: "array", items: { type: "string" }, description: "出现其中任一文字即成功" },
        none_of: { type: "array", items: { type: "string" }, description: "这些文字都消失才算成功" },
        timeout: { type: "integer", description: "毫秒，默认 8000" },
        stable: { type: "boolean", description: "是否要求画面静止，默认 true" },
      },
      async (a) =>
        brief(
          await call("wait_for", {
            any_of: a.any_of || [],
            none_of: a.none_of || [],
            timeout: a.timeout || 8000,
            stable: a.stable !== false,
          })
        )
    )
  );

  ctx.tools.register(
    make(
      "phone_drag",
      "在手机上拖拽：给 from/to 两段界面文字（如把「歌曲」拖到「收藏」），或直接给 x1,y1,x2,y2 坐标。" + LOOK_NOTE,
      {
        from: { type: "string", description: "拖拽起点上的文字" },
        to: { type: "string", description: "拖拽终点上的文字" },
        x1: { type: "integer" },
        y1: { type: "integer" },
        x2: { type: "integer" },
        y2: { type: "integer" },
      },
      async (a) =>
        brief(
          await call("drag", {
            from: a.from || "",
            to: a.to || "",
            x1: a.x1 || 0,
            y1: a.y1 || 0,
            x2: a.x2 || 0,
            y2: a.y2 || 0,
          })
        )
    )
  );

  ctx.tools.register(
    make(
      "phone_clip",
      "读写手机剪贴板：op=get 读当前内容，op=set 把 text 写进去（写完后可以在别的 App 里长按粘贴）。",
      {
        op: { type: "string", required: true, enum: ["get", "set"], description: "get 或 set" },
        text: { type: "string", description: "op=set 时要写入的文字" },
      },
      async (a) => {
        if (a.op === "set") return brief(await call("clipset", { text: a.text || "" }));
        const d = await call("clipget", {});
        return d && d.ok ? "剪贴板：" + (d.text || "（空）") : brief(d);
      }
    )
  );

  ctx.tools.register(
    make("phone_now", "问一句现在手机停在哪个 App、哪个界面。" + LOOK_NOTE, {}, async () => {
      const d = await call("current_app", {});
      if (!d || d.ok !== true) return brief(d);
      return (d.label ? d.label + "（" + d.pkg + "）" : d.pkg || "?") + " / " + (d.win || "?");
    })
  );
}
