using System.Text;
using System.Text.Json;

namespace Novrin.Agent.Core;

/// <summary>Type: "status", "unlock" (Code), "ask_more_time" (Minutes, Note), "foreground" (Process; accepted from older trays but ignored).</summary>
public sealed record PipeRequest(string Type, string? Code = null, int? Minutes = null, string? Note = null, string? Process = null);

/// <param name="Locked">The calling session must show the lock screen (<see cref="LockDecision"/>); always false for a session the rules do not apply to.</param>
/// <param name="LockReason"><see cref="LockDecision.ParentLock"/> or <see cref="LockDecision.Bedtime"/> while locked.</param>
/// <param name="LockUntil">When the lock ends by itself; null while unlocked or when a parent must end it.</param>
public sealed record AgentStatus(int Balance, int UsedToday, int DailyCap, string Mode, bool FunAllowed, DateTimeOffset? OverrideUntil, string PlanToday,
    bool Locked = false, string? LockReason = null, DateTimeOffset? LockUntil = null);

/// <param name="Error">bad_request, not_enrolled, wrong_code, locked_out, too_many_requests.</param>
public sealed record PipeResponse(bool Ok, string? Error = null, AgentStatus? Status = null, DateTimeOffset? OverrideUntil = null, DateTimeOffset? LockedUntil = null);

/// <summary>One JSON object per line, at most <see cref="MaxMessageBytes"/> bytes, each way.</summary>
public static class PipeProtocol
{
    public const string PipeName = "NovrinAgent";
    public const int MaxMessageBytes = 4096;

    public static async Task WriteAsync<T>(Stream s, T message, CancellationToken ct)
    {
        var bytes = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(message, AgentRules.Json).Replace("\r", "").Replace("\n", "") + "\n");
        await s.WriteAsync(bytes, ct);
        await s.FlushAsync(ct);
    }

    /// <summary>Returns null on end of stream, an over-long line or invalid JSON.</summary>
    public static async Task<T?> ReadAsync<T>(Stream s, CancellationToken ct) where T : class
    {
        var buffer = new byte[MaxMessageBytes];
        int n = 0;
        while (n < buffer.Length)
        {
            int read = await s.ReadAsync(buffer.AsMemory(n, 1), ct);
            if (read == 0) return null;
            if (buffer[n] == (byte)'\n')
            {
                try { return JsonSerializer.Deserialize<T>(buffer.AsSpan(0, n), AgentRules.Json); }
                catch (JsonException) { return null; }
            }
            n++;
        }
        return null;
    }
}
