// Called only in the official login document. Recheck the origin here because
// navigation can finish between the native URL check and script execution.
({kind, account, password, fromVault = false, checkRejection = false}) => {
  const school = kind === "account";
  const valid = location.protocol === "https:" && (school
    ? ["vpn.nynu.edu.cn", "authserver.nynu.edu.cn"].includes(location.hostname) && location.pathname.endsWith("/authserver/login")
    : location.hostname === "passport2.chaoxing.com" && location.pathname === "/login");
  if (!valid) return false;
  // 只返回明确拒绝的布尔值，页面正文和表单内容不离开认证页。
  if (checkRejection) {
    if (!school) return false;
    return [...document.querySelectorAll("#showErrorTip, #formErrorTip, .form-error, [role=alert]")]
      .some(el => el.getClientRects().length && getComputedStyle(el).visibility === "visible" &&
        /^(?:(?:用户名|账号|帐号|学号)(?:或|和|\/))?密码(?:输入)?(?:有误|错误|不正确|已失效|已变更)(?:$|[！!，,。.；;])/.test(
          (el.innerText || "").replace(/\s/g, "")));
  }
  if (fromVault && [...document.querySelectorAll(
      'input[autocomplete="one-time-code"], input[name*="captcha" i], input[id*="captcha" i], iframe[src*="captcha" i], #vercode, #smsCode, .yidun_popup, .cx-captcha-slider'
    )].some(el => el.getClientRects().length && getComputedStyle(el).visibility === "visible")) return false;
  const form = school ? document.querySelector("form#pwdFromId, form#loginFromId") : document;
  const user = form?.querySelector(school ? "#username" : "#phone");
  const pass = form?.querySelector(school ? "#password" : "#pwd");
  const submit = form?.querySelector(school ? "#login_submit" : "#loginBtn");
  if (!user || !pass || !submit) return false;
  for (const [input, value] of [[user,account],[pass,password]]) {
    input.value = value;
    input.dispatchEvent(new Event("input",{bubbles:true}));
    input.dispatchEvent(new Event("change",{bubbles:true}));
  }
  submit.click();
  return true;
}
