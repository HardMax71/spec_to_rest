import { NextResponse } from "next/server";
import { hasDafny, loadTargets } from "@/lib/targets";

export const dynamic = "force-dynamic";
export const runtime = "nodejs";

export async function GET() {
  const [targets, synthesis] = await Promise.all([loadTargets(), hasDafny()]);
  return NextResponse.json({ ...targets, synthesis }, {
    headers: { "cache-control": "public, s-maxage=300, stale-while-revalidate=86400" },
  });
}
