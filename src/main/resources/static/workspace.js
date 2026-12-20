'use strict';
const workspaceKey = localStorage.getItem('kiselka-profile') || crypto.randomUUID();
localStorage.setItem('kiselka-profile', workspaceKey);
const profileHeaders = {'X-Workspace-Key': workspaceKey};
const workspace = $('workspace');
let section = '';
let subscribed = false;

async function request(path, method = 'GET', body) {
  const options = {method, headers: {...profileHeaders}};
  if (body instanceof FormData) options.body = body;
  else if (body) {
    options.headers['Content-Type'] = 'application/json';
    options.body = JSON.stringify(body);
  }
  const resp = await fetch('/api/workspace' + path, options);
  const text = await resp.text();
  const result = text ? JSON.parse(text) : null;
  if (!resp.ok) throw new Error(result?.error || 'Не удалось выполнить запрос');
  return result;
}

function safe(callback) {
  return async event => {
    event?.preventDefault();
    $('notice').textContent = '';
    const button = event?.submitter || event?.currentTarget;
    if (button instanceof HTMLButtonElement) button.disabled = true;
    try { await callback(event); }
    catch (error) { $('notice').textContent = error.message; }
    finally { if (button instanceof HTMLButtonElement) button.disabled = false; }
  };
}

function entry(target, text, actions = {}) {
  const row = document.createElement('div');
  row.className = 'entry';
  row.textContent = text;
  const bar = document.createElement('div');
  bar.className = 'actions';
  for (const [label, action] of Object.entries(actions)) {
    const button = document.createElement('button');
    button.textContent = label;
    button.onclick = safe(action);
    if (label === 'Удалить') button.className = 'danger';
    bar.append(button);
  }
  if (bar.childElementCount) row.append(bar);
  target.append(row);
}

const localDate = ms => new Date(ms).toLocaleString('ru-RU', {dateStyle:'short', timeStyle:'short'});
const actionTitles = {REMINDER:'Напоминание', PROMPT:'Задание ИИ', SEARCH:'Поиск', SUMMARY:'Обработка файла'};
const states = {QUEUED:'В очереди', RUNNING:'Выполняется', DONE:'Готово', FAILED:'Ошибка'};

async function update() {
  const state = await request('?sessionId=' + encodeURIComponent(sessionId));
  if (!subscribed) { subscribe(state.streamId); subscribed = true; }
  $('privacy').textContent = state.model
    ? 'Персональные данные доступны настроенной модели. Хранение — в базе агента.'
    : 'Внешняя модель для личных данных отключена. Доступны поиск и напоминания.';
  $('factsList').replaceChildren();
  for (const fact of state.facts) {
    entry($('factsList'), fact.text, {
      'Изменить': async () => {
        const text = prompt('Изменить запись', fact.text);
        if (text) await change('/facts/' + fact.id, 'PUT', {text});
      },
      'Удалить': () => remove('/facts/' + fact.id, 'Удалить эту запись из памяти?')
    });
  }
  if (!state.facts.length) entry($('factsList'), 'Пока нет сохранённых фактов.');
  const selected = $('scope').value;
  $('scope').replaceChildren(new Option('Все документы',''));
  $('filesList').replaceChildren();
  for (const file of state.files) {
    $('scope').add(new Option(file.name, file.id));
    entry($('filesList'), file.name + ' · ' + file.parts + ' фрагм.', {
      'Спросить': () => { $('scope').value = file.id; $('question').focus(); },
      'Пересказать': () => answer(file.id, '', true),
      'Удалить': async () => {
        await remove('/files/' + file.id, 'Удалить текст файла и результаты его обработки при загрузке?');
        $('response').replaceChildren();
      }
    });
  }
  if (state.files.some(f => String(f.id) === selected)) $('scope').value = selected;
  $('jobsList').replaceChildren();
  for (const job of state.jobs) {
    const path = '/jobs/' + job.id;
    const actions = {};
    if (job.next || job.trigger !== 'ONCE') {
      actions[job.enabled ? 'Пауза' : 'Возобновить'] = () => change(path, 'PATCH', {enabled: !job.enabled});
    }
    if (job.trigger !== 'UPLOAD') {
      actions['Запустить сейчас'] = async () => {
        await change(path + '/run', 'POST');
        $('notice').textContent = 'Задание в очереди. Результат появится в чате.';
      };
    }
    actions['Удалить'] = () => remove(path, 'Удалить задачу и историю её запусков?');
    const status = !job.enabled ? (job.trigger === 'ONCE' && !job.next ? 'Завершено' : 'Пауза')
      : job.next ? 'Следующий запуск ' + localDate(job.next) : 'При загрузке документа';
    entry($('jobsList'), actionTitles[job.action] + ' · ' + status + '\n' + job.text
        + (job.cron ? '\n' + job.cron + ' · ' + job.zone : ''), actions);
  }
  if (!state.jobs.length) entry($('jobsList'), 'Здесь появятся созданные задания.');
}

async function change(path, method, body) {
  await request(path, method, body);
  await update();
}
async function remove(path, question) {
  if (confirm(question)) await change(path, 'DELETE');
}

async function answer(fileId, question, summary) {
  const target = $('response');
  target.textContent = 'Читаю документы…';
  try {
    const result = await request('/ask', 'POST', {fileId,question,summary});
    target.textContent = result.text;
    result.sources.forEach((source, i) => {
      const details = document.createElement('details');
      details.open = !result.generated;
      const title = document.createElement('summary');
      title.textContent = '[' + (i + 1) + '] ' + source.name + ' · ' + source.location + ' · №' + source.part;
      details.append(title, document.createTextNode(source.text));
      target.append(details);
    });
    target.scrollIntoView({block:'nearest'});
  } catch (e) { target.textContent = e.message; }
}
async function upload(file) {
  if (!file) return;
  if (file.size > 10485760) throw new Error('Файл больше 10 МБ');
  const body = new FormData();
  body.append('file', file);
  $('notice').textContent = 'Читаю файл…';
  const info = await request('/files','POST',body);
  await update();
  $('scope').value = info.id;
  $('notice').textContent = 'Документ добавлен. Задайте вопрос или выберите «Пересказать».';
  $('question').focus();
}

$('document').onchange = safe(() => {
  const file = $('document').files[0];
  $('document').value = '';
  return upload(file);
});
$('dropbox').ondragover = e => e.preventDefault();
$('dropbox').ondrop = safe(e => upload(e.dataTransfer.files[0]));
$('askForm').onsubmit = safe(() => answer(Number($('scope').value) || null, $('question').value, false));
$('factForm').onsubmit = safe(async () => {
  await change('/facts', 'POST', {text:$('fact').value});
  $('fact').value = '';
});

function scheduleFields() {
  const type = $('trigger').value;
  $('time').hidden = !['daily','weekdays','weekly'].includes(type);
  $('weekday').hidden = type !== 'weekly';
  $('once').hidden = type !== 'once';
  $('cron').hidden = type !== 'custom';
  $('action').hidden = type === 'upload';
  $('task').placeholder = type === 'upload' ? 'Например, выдели сроки и ответственных'
    : {REMINDER:'О чём напомнить?', PROMPT:'Что подготовить?', SEARCH:'Какие слова искать?'}[$('action').value];
}
$('trigger').onchange = $('action').onchange = scheduleFields;
$('jobForm').onsubmit = safe(async () => {
  const type = $('trigger').value;
  const [hour,minute] = $('time').value.split(':').map(Number);
  const day = type === 'weekly' ? $('weekday').value : type === 'weekdays' ? 'MON-FRI' : '*';
  const cron = type === 'custom' ? $('cron').value : '0 ' + minute + ' ' + hour + ' * * ' + day;
  await change('/jobs','POST',{
    trigger: type === 'upload' ? 'UPLOAD' : type === 'once' ? 'ONCE' : 'CRON',
    cron, zone:Intl.DateTimeFormat().resolvedOptions().timeZone,
    action:type === 'upload' ? 'SUMMARY' : $('action').value, text:$('task').value,
    at:type === 'once' ? new Date($('once').value).getTime() : null
  });
  $('task').value = '';
});

const delivered = new Set();
let checking = false;
async function results() {
  if (checking) return;
  checking = true;
  try {
    const rows = await request('/runs');
    if (section === 'runs') {
      $('runsList').replaceChildren();
      for (const run of rows) {
        const when = run.finished ? ' · ' + localDate(run.finished) : '';
        entry($('runsList'), states[run.state] + when + ' · ' + run.task + '\n' + (run.result || ''));
      }
      if (!rows.length) entry($('runsList'), 'Результаты запусков появятся здесь.');
    }
    for (const row of rows.slice().reverse()) {
      if (!row.finished || row.seen || document.hidden) continue;
      if (!delivered.has(row.id)) {
        bubble('agent', 'Задача №' + row.jobId + ' · ' + row.task + '\n' + row.result);
        delivered.add(row.id);
      }
      await request('/runs/' + row.id + '/seen', 'POST');
    }
  } finally { checking = false; }
}

document.querySelectorAll('[data-panel]').forEach(button => button.onclick = safe(async () => {
  section = button.dataset.panel;
  $('panelTitle').textContent = button.textContent;
  workspace.querySelectorAll('section').forEach(el => el.hidden = el.id !== section);
  workspace.showModal();
  workspace.scrollTop = 0;
  await update();
  if (section === 'runs') await results();
}));
$('closePanel').onclick = () => workspace.close();
workspace.onclose = () => { section = ''; };
$('restart').onclick = () => {
  if (!sendButton.disabled && confirm('Начать новый диалог? Память, документы и задания сохранятся.')) {
    localStorage.setItem('agent-session', crypto.randomUUID());
    location.reload();
  }
};
update().then(results).catch(e => bubble('agent error', e.message));
setInterval(() => results().catch(() => {}), 10000);
