(function () {
  try {
    var choice = localStorage.getItem("audit-theme") || "system";
    var dark = choice === "dark" || (choice !== "light" && window.matchMedia("(prefers-color-scheme: dark)").matches);
    document.documentElement.setAttribute("data-theme", dark ? "dark" : "light");
    document.documentElement.setAttribute("data-theme-choice", choice);
    // 디자인: 기본은 화려한 v3(aurora), '단정'을 고르면 예전 v2
    if (localStorage.getItem("audit-look") !== "classic") document.documentElement.classList.add("aurora");
  } catch (e) {
    document.documentElement.classList.add("aurora");
    document.documentElement.setAttribute("data-theme", "light");
  }
})();
