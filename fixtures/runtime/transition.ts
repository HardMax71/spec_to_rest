import assert from "node:assert/strict";
import { prisma } from "./src/prisma.js";
import { reopen } from "./src/services/todo.js";

const done = new Date("2026-01-01T00:00:00Z");
try {
  await prisma.serviceState.upsert({
    where: { id: 1n },
    update: { nextId: 3n },
    create: { id: 1n, nextId: 3n },
  });
  for (const id of [1n, 2n]) {
    const data = {
      title: "Read",
      priority: "LOW" as const,
      tags: [],
      status: "DONE" as const,
      created_at: done,
      updated_at: new Date(done.getTime() + (Number(id) - 1) * 1000),
      completed_at: done,
    };
    await prisma.todo.upsert({ where: { id }, create: { id, ...data }, update: data });
  }
  await assert.rejects(reopen(99), { status: 404, message: "not found" });
  await assert.rejects(reopen(1), { status: 409, message: "precondition failed" });
  await reopen(2);
  const rows = await prisma.todo.findMany({
    where: { id: { in: [1n, 2n, 99n] } },
    orderBy: { id: "asc" },
    select: { status: true, completed_at: true },
  });
  assert.deepEqual(rows, [
    { status: "DONE", completed_at: done },
    { status: "IN_PROGRESS", completed_at: null },
  ]);
} finally {
  await prisma.$disconnect();
}
