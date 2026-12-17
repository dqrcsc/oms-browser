import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';

const ktSource = fs.readFileSync(
  new URL('../core/page-engine/src/main/kotlin/com/oms/browser/page/BrowserDocumentScripts.kt', import.meta.url),
  'utf8'
);

const match = ktSource.match(/val tabSleepSafetyProbeScript = """([\s\S]*?)"""\.trimIndent\(\)/);
assert.ok(match, 'tabSleepSafetyProbeScript must exist in BrowserDocumentScripts.kt');
const probeScript = match[1];

function runProbe({
  readyState = 'complete',
  designMode = 'off',
  editableDirty = false,
  activeElement = null,
  fields = [],
  media = []
} = {}) {
  const doc = {
    readyState,
    designMode,
    activeElement,
    querySelectorAll(selector) {
      if (selector === 'input, textarea, select') return fields;
      if (selector === 'video, audio') return media;
      return [];
    }
  };
  const sandbox = {
    document: doc,
    window: { __omsEditableDirty: editableDirty }
  };
  return vm.runInNewContext(probeScript, sandbox);
}

test('allows sleeping pages with untouched search inputs, hidden inputs, iframes or charts', () => {
  const result = runProbe({
    fields: [
      { tagName: 'INPUT', type: 'search', value: 'kotlin webview', defaultValue: 'kotlin webview' },
      { tagName: 'INPUT', type: 'hidden', value: 'csrf_123', defaultValue: '' },
      { tagName: 'INPUT', type: 'submit', value: 'Go', defaultValue: '' },
      { tagName: 'TEXTAREA', value: '', defaultValue: '' },
      { tagName: 'SELECT', options: [{ selected: true, defaultSelected: true }, { selected: false, defaultSelected: false }] }
    ],
    media: [{ paused: true, currentTime: 0 }]
  });
  assert.equal(result, true);
});

test('protects pages with user-modified inputs, checkboxes, selects, files, or passwords', () => {
  assert.equal(runProbe({
    fields: [{ tagName: 'INPUT', type: 'text', value: 'draft', defaultValue: '' }]
  }), false);

  assert.equal(runProbe({
    fields: [{ tagName: 'INPUT', type: 'checkbox', checked: true, defaultChecked: false }]
  }), false);

  assert.equal(runProbe({
    fields: [{ tagName: 'INPUT', type: 'file', files: [{ name: 'doc.pdf' }] }]
  }), false);

  assert.equal(runProbe({
    fields: [{ tagName: 'INPUT', type: 'password', value: 'secret', defaultValue: 'secret' }]
  }), false);

  assert.equal(runProbe({
    fields: [{ tagName: 'SELECT', options: [{ selected: false, defaultSelected: true }, { selected: true, defaultSelected: false }] }]
  }), false);
});

test('protects non-empty textarea drafts and dirty or active contenteditable editors', () => {
  // Matches EverydayNavigationTest /draft fixture: <textarea>Unsent</textarea>
  assert.equal(runProbe({
    fields: [{ tagName: 'TEXTAREA', value: 'Unsent', defaultValue: 'Unsent' }]
  }), false);

  assert.equal(runProbe({ editableDirty: true }), false);
  assert.equal(runProbe({ activeElement: { isContentEditable: true } }), false);
});

test('protects active or partially watched media and incomplete/designMode documents', () => {
  assert.equal(runProbe({ media: [{ paused: false, currentTime: 0 }] }), false);
  assert.equal(runProbe({ media: [{ paused: true, currentTime: 18 }] }), false);
  assert.equal(runProbe({ readyState: 'interactive' }), false);
  assert.equal(runProbe({ designMode: 'on' }), false);
});
