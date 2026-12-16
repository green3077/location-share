function toast(message, duration = 2500) {
  const container = document.getElementById("toast-container");
  const el = document.createElement("div");
  el.className = "toast";
  el.textContent = message;
  container.appendChild(el);
  requestAnimationFrame(() => el.classList.add("show"));
  setTimeout(() => {
    el.classList.remove("show");
    setTimeout(() => el.remove(), 300);
  }, duration);
}

// input:true면 입력창을 보여주고, 확인 시 입력한 문자열(취소 시 false)을 돌려준다.
// 그 외에는 기존대로 확인 true / 취소 false.
function confirmDialog(message, { okText = "확인", cancelText = "취소", input = false } = {}) {
  return new Promise((resolve) => {
    const overlay = document.getElementById("confirm-overlay");
    const inputHtml = input
      ? `<input type="password" id="confirmInput" class="select-input" style="width:100%;margin-bottom:12px" autocomplete="off">`
      : "";
    overlay.innerHTML = `
      <div class="confirm-box">
        <p>${message}</p>
        ${inputHtml}
        <div class="confirm-actions">
          <button class="btn-secondary" id="confirmCancel">${cancelText}</button>
          <button class="btn-primary" id="confirmOk">${okText}</button>
        </div>
      </div>`;
    overlay.classList.remove("hidden");
    const field = input ? overlay.querySelector("#confirmInput") : null;
    const cleanup = (result) => {
      overlay.classList.add("hidden");
      overlay.innerHTML = "";
      resolve(result);
    };
    overlay.querySelector("#confirmOk").addEventListener("click", () => cleanup(input ? field.value : true));
    overlay.querySelector("#confirmCancel").addEventListener("click", () => cleanup(false));
    if (field) {
      field.focus();
      field.addEventListener("keydown", (e) => {
        if (e.key === "Enter") cleanup(field.value);
      });
    }
  });
}
