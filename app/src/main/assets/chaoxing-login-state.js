// Inspect the official UI so that the same page can handle verification.
(() => {
  if (location.protocol !== "https:" ||
      !/^passport\d*\.chaoxing\.com$/.test(location.hostname)) return {};

  const visible = (element) => {
    const rect = element.getBoundingClientRect();
    if (rect.width <= 1 || rect.height <= 1 || rect.right <= 0 || rect.bottom <= 0) return false;
    for (let current = element; current; current = current.parentElement) {
      const style = getComputedStyle(current);
      if (style.display === "none" || style.visibility === "hidden" || style.opacity === "0") return false;
    }
    return true;
  };
  const shown = (selector) => [...document.querySelectorAll(selector)].filter(visible);
  const challenge = shown([
    "#captcha iframe", "#captcha canvas", "#captcha [role='slider']",
    "#captcha [class*='slider']", "iframe[src*='captcha.chaoxing.com']",
    ".yidun_slider", ".yidun_popup", ".cx-captcha-slider",
    "#vercode", "#smsCode", "input[autocomplete='one-time-code']",
  ].join(",")).length > 0;

  const messages = shown("#err-txt, #phoneMsg, #pwdMsg, #vercodeMsg");
  const error = messages.map(element => element.innerText.trim()).find(Boolean);
  if (challenge && (!error || /验证码|验证失败|verification|captcha/i.test(error))) {
    return {verification: true};
  }
  if (error) return {
    error: error.replace(/\s+/g, " ").slice(0, 180),
    verificationError: /验证码|验证失败|verification|captcha/i.test(error),
  };
  if (location.hostname === "passport2.chaoxing.com" && location.pathname === "/login" &&
      ["#phone", "#pwd", "#loginBtn"].every(selector => shown(selector).length > 0)) return {passwordForm: true};
  return {};
})()
