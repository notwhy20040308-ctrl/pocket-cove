"""Local pairing entry. Only file paths and stable target IDs cross the CLI boundary."""
from pathlib import Path
import json
import subprocess
import threading
import queue
import tkinter as tk
from tkinter import filedialog, ttk

CLI = Path(__file__).with_name("cli.mjs")


def invoke(*args):
    result = subprocess.run(
        ["node", str(CLI), *args], capture_output=True, encoding="utf8", errors="replace",
        creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0), timeout=45,
    )
    if result.returncode:
        if "GATEWAY_MISMATCH" in result.stderr:
            raise ValueError("电脑身份与原记录不一致，请核对文件、地址和名称。")
        raise ValueError("无法导入。请核对配对文件、地址、目标电脑在线状态和 Node 版本。")
    return json.loads(result.stdout)


def configure(alias, file, address, name, session):
    if not alias or not file:
        raise ValueError("请填写电脑名，并选择配对文件。")
    if bool(name) != bool(session) or (session and ":" not in session):
        raise ValueError("如需指定联系人，请同时填写名称和完整会话编号。")
    if address and not address.startswith(("https://", "http://")):
        raise ValueError("直连地址需要包含 http:// 或 https://。")
    if not address and file.lower().endswith(".json"):
        raise ValueError("使用网关 JSON 时请填写直连地址。")
    paired = invoke("pair", "--alias", alias, "--connection-file", file,
                    *(["--url", address] if address else []))
    note = f"已连接 {alias} · {paired['routes']} 条可用线路 · {paired['gatewayId'][:12]}"
    if name:
        try:
            invoke("bind", "--gateway", alias, "--alias", name, "--session", session)
        except (ValueError, OSError, subprocess.SubprocessError):
            return note + "\n联系人未保存，请核对会话编号后重试。"
        note += f"\n已保存联系人 {name}。保留配对文件在原位置。"
    else:
        note += "\n请保留配对文件在原位置。"
    return note


def main():
    window = tk.Tk()
    window.title("Pocket Cove · 连接另一台电脑")
    pane = ttk.Frame(window, padding=20)
    pane.grid(sticky="nsew")
    window.columnconfigure(0, weight=1)
    pane.columnconfigure(1, weight=1)
    status = tk.StringVar(value="只验证连接，保存文件路径，不发送消息。")
    fields = []
    for i, (label, default) in enumerate([
        ("电脑名", "work"), ("配对文件", ""), ("直连地址", ""),
        ("联系人 · 可选", ""), ("会话编号 · 可选", ""),
    ]):
        value = tk.StringVar(value=default)
        fields.append(value)
        ttk.Label(pane, text=label).grid(row=i, column=0, sticky="w", pady=6, padx=(0,12))
        ttk.Entry(pane, width=47, textvariable=value).grid(row=i, column=1, sticky="ew")
    def choose():
        selected = filedialog.askopenfilename(title="选择配对链接文本或网关 JSON",
            filetypes=[("配对文件", "*.txt *.json"), ("所有文件", "*.*")])
        if selected:
            fields[1].set(selected)
    ttk.Button(pane, text="浏览…", command=choose).grid(row=1, column=2, padx=(8,0))
    ttk.Label(pane, text="配对链接文本可自动读取私网地址。JSON 需填地址，例如 http://电脑地址:8899。\n"
              "会话编号包含平台前缀。同名联系人会改指新目标，已提交的任务保留原目标。",
              wraplength=520).grid(row=5, columnspan=3, sticky="w", pady=10)
    results = queue.Queue()
    def poll():
        try:
            status.set(results.get_nowait())
            submit.state(["!disabled"])
        except queue.Empty:
            window.after(150, poll)
    def start():
        values = [field.get().strip() for field in fields]
        def run():
            try:
                results.put(configure(*values))
            except ValueError as exc:
                results.put(str(exc))
            except (OSError, subprocess.SubprocessError):
                results.put("启动或连接失败，请检查 Node 和目标地址。")
        submit.state(["disabled"])
        status.set("正在核对电脑身份…")
        threading.Thread(target=run, daemon=True).start()
        poll()
    submit = ttk.Button(pane, text="验证并保存", command=start)
    submit.grid(row=6, column=0, sticky="w")
    ttk.Label(pane, textvariable=status, wraplength=390).grid(row=6, column=1, columnspan=2, sticky="w")
    window.mainloop()


if __name__ == "__main__":
    main()
