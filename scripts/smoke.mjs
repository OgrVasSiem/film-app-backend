// Run against an isolated database with the catalog restored.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";

const base = process.argv[2];
assert.ok(base, "Usage: node scripts/smoke.mjs http://localhost:8081");
const origin = new URL(base).origin;
const accounts = [];

async function request(path, { token, method = "GET", body, status = 200 } = {}) {
    const response = await fetch(origin + path, {
        method,
        headers: {
            ...(token && { Authorization: "Bearer " + token }),
            ...(body && { "Content-Type": "application/json" })
        },
        body: body && JSON.stringify(body),
        signal: AbortSignal.timeout(15000)
    });
    assert.equal(response.status, status, method + " " + path);
    return response;
}

async function start() {
    const account = await (await request("/api/auth/start", { method: "POST", status: 201 })).json();
    accounts.push(account.token);
    return account;
}

async function pick(type, token) {
    return (await request("/api/" + type + "/recommendations/film", { token })).json();
}

try {
    await request("/health/ready");
    await request("/api/me", { status: 401 });
    await request("/admin/packs", { status: 401 });
    await request("/admin/packs/1/publish", { method: "POST", status: 401 });
    await request("/api/v1/packs", { status: 404 });

    for (const decision of ["WILL_WATCH", "WONT_WATCH", "WATCHED"]) {
        const { token, account } = await start();
        for (const type of ["films", "series"]) {
            const prefix = "/api/" + type;
            const initial = await Promise.all(Array.from({ length: 4 }, () => pick(type, token)));
            const first = initial[0];
            for (const result of initial) assert.deepEqual(result, first);
            assert.equal(first.completedToday, false);
            assert.ok(Number.isFinite(Date.parse(first.nextRefreshAt)));
            assert.ok(first.film, type + " requires seeded public cards");
            assert.equal(first.film.contentType, type);
            if (first.film.posterUrl) {
                await request(new URL(first.film.posterUrl).pathname);
            }

            const catalog = await (await request(prefix + "/catalog", { token })).json();
            assert.equal(catalog.sections.find(section => section.key === "SINGLE").availableCount, 1);
            const premium = catalog.packs.find(pack => pack.premium);
            if (premium) {
                await request(prefix + "/packs/" + premium.id + "/films/page", { token, status: 403 });
            }
            for (const pack of catalog.packs) await request(pack.coverUrl);

            const entry = prefix + "/library/" + first.film.id;
            await request(entry, { token, method: "PUT", body: { status: decision }, status: 204 });
            const expected = { ...first, completedToday: true };
            assert.deepEqual(await pick(type, token), expected);
            await request(entry, { token, method: "DELETE", status: 204 });
            assert.deepEqual(await pick(type, token), expected);
            const completed = await (await request(prefix + "/catalog", { token })).json();
            assert.equal(completed.sections.find(section => section.key === "SINGLE").availableCount, 0);
        }

        const password = "Test9" + randomUUID().slice(0, 12);
        const loginName = "smoke_" + randomUUID().slice(0, 12);
        await request("/api/me/login", { token, method: "PUT", body: { login: loginName } });
        await request("/api/me/password", { token, method: "PUT", body: { password } });
        const login = await request("/api/auth/login", {
            method: "POST", body: { login: loginName, password }
        });
        const secondSession = (await login.json()).token;
        assert.notEqual(secondSession, token);
        for (const type of ["films", "series"]) {
            assert.deepEqual(await pick(type, secondSession), await pick(type, token));
        }
    }
    console.log("OK: readiness, auth, both catalogs, media, Premium, all decisions and concurrent daily picks");
} finally {
    for (const token of accounts) {
        await request("/api/me", { token, method: "DELETE", body: { confirmed: true }, status: 204 });
    }
}
