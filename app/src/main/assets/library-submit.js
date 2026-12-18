// Fills the school CAS password form directly and submits it.
// AccountSync keeps using account-submit.js; this file is only for the library silent login.
({account, password}) => {
  if (location.protocol !== "https:" ||
      !["vpn.nynu.edu.cn", "authserver.nynu.edu.cn"].includes(location.hostname) ||
      !location.pathname.endsWith("/authserver/login")) return {error:"origin"};
  const form = document.querySelector("#pwdFromId");
  if (!form) return {error:"form"};
  const user = form.querySelector("#username");
  const pass = form.querySelector("#password");
  const salt = form.querySelector("#saltPassword");
  const key = form.querySelector("#pwdEncryptSalt")?.value || "";
  if (!user || !pass || !salt || !key || typeof encryptPassword !== "function") return {error:"form"};

  const visible = element => {
    if (!element) return false;
    const style = getComputedStyle(element);
    return element.getClientRects().length > 0 && style.visibility !== "hidden" && style.display !== "none";
  };
  if ([...document.querySelectorAll("#captchaDiv, #captcha, .yidun_popup, #vercode, .cx-captcha-slider")]
      .some(visible)) return {error:"captcha"};

  user.value = account;
  pass.value = password;
  user.removeAttribute("readonly");
  pass.removeAttribute("readonly");
  salt.value = encryptPassword(password, key);
  const cllt = form.querySelector("#cllt");
  if (cllt) cllt.value = "userNameLogin";
  form.submit();
  return {submitted:true};
}
