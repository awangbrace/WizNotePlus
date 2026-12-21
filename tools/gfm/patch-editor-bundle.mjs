#!/usr/bin/env node
/**
 * Minimal, anchored patch for share/files/wizeditor/wizEditorForMac.js.
 *
 * Modes:
 *   (no args)  apply patches; idempotent when already applied
 *   --check    exit 0 only when applied and every marker occurs exactly once
 *   --revert   undo the patches and compare the restored sha256 with the
 *              pre-patch sha256
 *
 * Every original/patched snippet is expected to occur exactly once.
 */
import { createHash } from 'node:crypto';
import { readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url));
const BUNDLE_PATH = path.resolve(
    SCRIPT_DIR,
    '../../share/files/wizeditor/wizEditorForMac.js'
);

// sha256 of the unmodified upstream bundle (before T4 patches).
const ORIGINAL_SHA256 =
    'd0a0650bb60b69411517c449e013377dce4d0901ed678148db7aa9fe03add340';

const PATCHES = [
    {
        name: 'A: markdownConvert makeHtml GFM branch',
        original: 'var A=g.makeHtml(b)',
        patched:
            'var A=(window.__wizGfmMode&&window.WizGfmRender&&window.WizMicromarkGfm)?window.WizGfmRender.renderMarkdown(b):g.makeHtml(b)'
    },
    {
        name: 'B: sequenceRender -> guarded renderMermaid(container)',
        original: 'T.sequenceRender(),g?g.on({body:f,readOnly:!0},t):t()',
        patched:
            'T.sequenceRender(),window.__wizGfmMode&&window.WizGfmRender&&window.WizGfmRender.renderMermaid&&function(){try{window.WizGfmRender.renderMermaid(f)}catch(e){console.error(e)}}(),g?g.on({body:f,readOnly:!0},t):t()'
    }
];

function sha256(text) {
    return createHash('sha256').update(text, 'utf8').digest('hex');
}

function count(haystack, needle) {
    if (!needle) {
        return 0;
    }
    let count = 0;
    let from = 0;
    for (;;) {
        const at = haystack.indexOf(needle, from);
        if (at < 0) {
            return count;
        }
        count++;
        from = at + needle.length;
    }
}

function inspect(source) {
    return PATCHES.map((patch) => ({
        name: patch.name,
        original: count(source, patch.original),
        patched: count(source, patch.patched)
    }));
}

function describe(state) {
    return state
        .map(
            (item) =>
                `  ${item.name}: original=${item.original} patched=${item.patched}`
        )
        .join('\n');
}

function assertApplied(source) {
    const state = inspect(source);
    const bad = state.filter(
        (item) => item.patched !== 1 || item.original !== 0
    );
    if (bad.length) {
        throw new Error(
            'bundle is not in the expected patched state:\n' + describe(state)
        );
    }
}

function assertOriginal(source) {
    const state = inspect(source);
    const bad = state.filter(
        (item) => item.original !== 1 || item.patched !== 0
    );
    if (bad.length) {
        throw new Error(
            'bundle is not in the expected original state:\n' + describe(state)
        );
    }
}

function applyPatches(source) {
    let out = source;
    for (const patch of PATCHES) {
        const hits = count(out, patch.original);
        if (hits !== 1) {
            throw new Error(
                `anchor for "${patch.name}" occurs ${hits} times (expected exactly 1)`
            );
        }
        out = out.replace(patch.original, () => patch.patched);
    }
    assertApplied(out);
    return out;
}

function revertPatches(source) {
    let out = source;
    for (const patch of PATCHES) {
        const hits = count(out, patch.patched);
        if (hits !== 1) {
            throw new Error(
                `patched marker for "${patch.name}" occurs ${hits} times (expected exactly 1)`
            );
        }
        out = out.replace(patch.patched, () => patch.original);
    }
    assertOriginal(out);
    return out;
}

function main() {
    const args = process.argv.slice(2);
    if (args.length > 1) {
        console.error('usage: node tools/gfm/patch-editor-bundle.mjs [--check|--revert]');
        process.exit(2);
    }
    const mode = args[0] || '--apply';
    if (mode !== '--apply' && mode !== '--check' && mode !== '--revert') {
        console.error(`unknown option: ${mode}`);
        console.error('usage: node tools/gfm/patch-editor-bundle.mjs [--check|--revert]');
        process.exit(2);
    }

    const source = readFileSync(BUNDLE_PATH, 'utf8');
    const beforeHash = sha256(source);
    const state = inspect(source);
    console.log(`bundle: ${BUNDLE_PATH}`);
    console.log(`sha256: ${beforeHash}`);

    if (mode === '--check') {
        try {
            assertApplied(source);
            console.log('check: PASS (both patches applied, each marker occurs exactly once)');
            process.exit(0);
        } catch (error) {
            console.error(`check: FAIL: ${error.message}`);
            process.exit(1);
        }
    }

    if (mode === '--apply') {
        const allApplied = state.every(
            (item) => item.patched === 1 && item.original === 0
        );
        if (allApplied) {
            console.log('apply: already applied, skipping (idempotent)');
            process.exit(0);
        }
        const allOriginal = state.every(
            (item) => item.original === 1 && item.patched === 0
        );
        if (!allOriginal) {
            console.error('apply: FAIL: mixed or unexpected bundle state:\n' + describe(state));
            process.exit(1);
        }
        if (beforeHash !== ORIGINAL_SHA256) {
            console.error(
                `apply: FAIL: pre-patch sha256 ${beforeHash} != expected ${ORIGINAL_SHA256}`
            );
            process.exit(1);
        }
        let patched;
        try {
            patched = applyPatches(source);
        } catch (error) {
            console.error(`apply: FAIL: ${error.message}`);
            process.exit(1);
        }
        writeFileSync(BUNDLE_PATH, patched, 'utf8');
        console.log(`patches applied: ${PATCHES.length}`);
        console.log(`sha256 after apply: ${sha256(patched)}`);
        process.exit(0);
    }

    // --revert
    const allOriginal = state.every(
        (item) => item.original === 1 && item.patched === 0
    );
    if (allOriginal) {
        console.log('revert: already original, skipping');
        console.log(`sha256 original: ${beforeHash}`);
        console.log(`sha256 expected: ${ORIGINAL_SHA256}`);
        console.log(
            beforeHash === ORIGINAL_SHA256
                ? 'revert: MATCH'
                : 'revert: MISMATCH (source differs from pre-patch baseline)'
        );
        process.exit(beforeHash === ORIGINAL_SHA256 ? 0 : 1);
    }
    const allApplied = state.every(
        (item) => item.patched === 1 && item.original === 0
    );
    if (!allApplied) {
        console.error('revert: FAIL: mixed or unexpected bundle state:\n' + describe(state));
        process.exit(1);
    }
    let reverted;
    try {
        reverted = revertPatches(source);
    } catch (error) {
        console.error(`revert: FAIL: ${error.message}`);
        process.exit(1);
    }
    const afterHash = sha256(reverted);
    console.log(`sha256 after revert: ${afterHash}`);
    console.log(`sha256 expected:     ${ORIGINAL_SHA256}`);
    if (afterHash === ORIGINAL_SHA256) {
        writeFileSync(BUNDLE_PATH, reverted, 'utf8');
        console.log('revert: MATCH (restored bundle is byte-identical to pre-patch)');
        process.exit(0);
    }
    console.error(
        'revert: MISMATCH (restored bundle differs from pre-patch baseline; file not written)'
    );
    process.exit(1);
}

main();
