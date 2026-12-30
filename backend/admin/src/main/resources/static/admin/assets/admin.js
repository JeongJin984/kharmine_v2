// Admin 최소 스크립트 (admin ARCH 2장): 위험 동작 확인 대화상자, 재인증 남은 시간, 실행 중 작업 화면 자동 새로고침, 상단 펼침 메뉴 닫기.
// 외부 라이브러리·CDN 없음. 스크립트가 없어도 모든 폼은 서버에서 그대로 동작한다.
document.addEventListener("DOMContentLoaded", function () {
  // data-confirm이 있는 폼은 제출 전에 한 번 더 묻는다.
  document.querySelectorAll("form[data-confirm]").forEach(function (form) {
    form.addEventListener("submit", function (event) {
      if (!window.confirm(form.getAttribute("data-confirm"))) {
        event.preventDefault();
      }
    });
  });

  // data-confirm이 있는 제출 버튼은 그 버튼으로 낼 때만 묻는다(검증 전용·실제 반영 버튼을 구분).
  document.querySelectorAll("button[data-confirm]").forEach(function (button) {
    button.addEventListener("click", function (event) {
      if (!window.confirm(button.getAttribute("data-confirm"))) {
        event.preventDefault();
      }
    });
  });

  // 재인증 남은 시간(분:초).
  document.querySelectorAll("[data-seconds-left]").forEach(function (element) {
    var left = parseInt(element.getAttribute("data-seconds-left"), 10);
    var countdown = element.querySelector(".countdown");
    if (!countdown || isNaN(left)) {
      return;
    }
    var tick = function () {
      if (left <= 0) {
        countdown.textContent = "만료";
        return;
      }
      var minutes = Math.floor(left / 60);
      var seconds = left % 60;
      countdown.textContent = minutes + ":" + (seconds < 10 ? "0" : "") + seconds;
      left -= 1;
      window.setTimeout(tick, 1000);
    };
    tick();
  });

  // 실행 중인 작업 화면은 10초마다 새로 고친다(입력 중인 폼이 있으면 건너뛴다).
  var refresh = document.querySelector("[data-auto-refresh]");
  if (refresh) {
    var seconds = parseInt(refresh.getAttribute("data-auto-refresh"), 10) || 10;
    window.setInterval(function () {
      var active = document.activeElement;
      var typing = active && (active.tagName === "TEXTAREA" || active.tagName === "INPUT" || active.tagName === "SELECT");
      if (!typing) {
        window.location.reload();
      }
    }, seconds * 1000);
  }

  // 상단 펼침 메뉴: 하나를 열면 나머지를 닫고, 바깥을 누르거나 Esc를 누르면 닫는다.
  var menus = document.querySelectorAll(".top details.menu");
  var closeMenus = function (except) {
    menus.forEach(function (menu) {
      if (menu !== except) {
        menu.removeAttribute("open");
      }
    });
  };
  menus.forEach(function (menu) {
    menu.addEventListener("toggle", function () {
      if (menu.open) {
        closeMenus(menu);
      }
    });
  });
  document.addEventListener("click", function (event) {
    if (!event.target.closest || !event.target.closest(".top details.menu")) {
      closeMenus(null);
    }
  });
  document.addEventListener("keydown", function (event) {
    if (event.key === "Escape") {
      menus.forEach(function (menu) {
        if (menu.open) {
          menu.removeAttribute("open");
          menu.querySelector("summary").focus();
        }
      });
    }
  });

  // 운영자 비밀번호 설정: 링크의 조각(#token=…)을 숨김 필드로 옮기고 주소에서 지운다. 조각은 서버로 전송되지 않는다.
  var tokenForm = document.querySelector("form[data-token-from-fragment]");
  if (tokenForm) {
    var field = tokenForm.querySelector("input[name=token]");
    var match = /(?:^#|&)token=([^&]+)/.exec(window.location.hash);
    if (match) {
      field.value = decodeURIComponent(match[1]);
      window.history.replaceState(null, "", window.location.pathname);
    }
    if (!field.value) {
      var missing = document.querySelector("[data-token-missing]");
      if (missing) {
        missing.hidden = false;
      }
      tokenForm.querySelector("button[type=submit]").disabled = true;
    }
  }
});
