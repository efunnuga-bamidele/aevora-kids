using System.Text;
using Aevora.Agent.Core;
using Aevora.Rules;

namespace Aevora.Agent.Tests;

internal sealed class MemoryStore : IAgentStore
{
    public List<AgentEvent> Events { get; } = [];
    public int LedgerSaves { get; private set; }
    public List<TimeRequest> Requests { get; private set; } = [];
    public void SaveLedger(FunLedger ledger) => LedgerSaves++;
    public void SaveRequests(IReadOnlyList<TimeRequest> requests) => Requests = requests.ToList();
    public void AppendEvent(AgentEvent e) => Events.Add(e);
}

/// <summary>A store that throws like a file a child holds open while <see cref="Fail"/> is set.</summary>
internal sealed class FlakyStore : IAgentStore
{
    public bool Fail { get; set; } = true;
    public (int Balance, int UsedToday)? SavedLedger { get; private set; }
    public List<TimeRequest> Requests { get; private set; } = [];
    public List<AgentEvent> Events { get; } = [];
    public void SaveLedger(FunLedger ledger) { Throw(); SavedLedger = (ledger.Balance, ledger.UsedToday); }
    public void SaveRequests(IReadOnlyList<TimeRequest> requests) { Throw(true); Requests = requests.ToList(); }
    public void AppendEvent(AgentEvent e) { Throw(); Events.Add(e); }
    private void Throw(bool access = false)
    {
        if (!Fail) return;
        if (access) throw new UnauthorizedAccessException("denied");
        throw new IOException("The process cannot access the file because it is being used by another process.");
    }
}

/// <summary>A store whose every save throws <see cref="InvalidOperationException"/> while <see cref="Fail"/> is set.</summary>
internal sealed class BrokenStore : IAgentStore
{
    public bool Fail { get; set; } = true;
    public int LedgerSaves { get; private set; }
    public List<AgentEvent> Events { get; } = [];
    public void SaveLedger(FunLedger ledger) { Throw(); LedgerSaves++; }
    public void SaveRequests(IReadOnlyList<TimeRequest> requests) => Throw();
    public void AppendEvent(AgentEvent e) { Throw(); Events.Add(e); }
    private void Throw() { if (Fail) throw new InvalidOperationException("store is broken"); }
}

internal static class Sids
{
    public const string System = "S-1-5-18";
    public const string Administrators = "S-1-5-32-544";
    public const string TrustedInstaller = "S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464";
    public const string Child = "S-1-5-21-1004336348-1177238915-682003330-1001";
}

/// <summary>
/// Every file is owned by <paramref name="owner"/> unless its entry names another owner; files with no entry have no
/// version-resource names. With a null owner, files with no entry cannot be read at all.
/// </summary>
internal sealed class FakeExeInfo(Dictionary<string, ExeIdentity>? ids = null, string? owner = Sids.TrustedInstaller) : IExeInfo
{
    public int Reads { get; private set; }
    public ExeIdentity? Read(string imagePath)
    {
        Reads++;
        if (ids is not null && ids.TryGetValue(imagePath, out var id)) return id.OwnerSid is null ? id with { OwnerSid = owner } : id;
        return owner is null ? null : new ExeIdentity(null, null, owner);
    }
}

public class ProcessPolicyTests
{
    private const string Win = @"C:\Windows";
    private static readonly SystemPaths Paths = new(Win, @"C:\Program Files", @"C:\Program Files (x86)", @"C:\Program Files\Aevora");
    private static readonly AgentRules Rules = AgentRules.Parse("""
        { "apps": { "fun": ["minecraft.exe", "explorer.exe"], "blocked": ["roblox.exe", "svchost.exe"] }, "child_accounts": ["tobi"] }
        """);
    private static readonly AgentRules NoLists = AgentRules.Parse("""{ "child_accounts": ["tobi"] }""");

    private static ProcessInfo P(string name, string? path = @"C:\Games\x.exe", int session = 1, int pid = 100, string? user = "tobi")
        => new(pid, name, session, path, user);

    private static ProcessAction Decide(ProcessInfo p, bool funAllowed, AgentRules? rules = null, IExeInfo? exe = null)
        => ProcessPolicy.Decide(p, rules ?? Rules, funAllowed, selfPid: 999, Paths, exe ?? new FakeExeInfo());

    [Theory]
    [InlineData("svchost", @"C:\Windows\System32\svchost.exe", 1)]
    [InlineData("explorer", @"C:\Windows\explorer.exe", 1)]
    [InlineData("minecraft", @"C:\Games\minecraft.exe", 0)]
    [InlineData("anything", @"C:\WINDOWS\System32\notepad.exe", 1)]
    [InlineData("svchost", @"C:\Windows\SysWOW64\svchost.exe", 1)]
    [InlineData("explorer", @"C:\Windows\SystemApps\Microsoft.Windows.StartMenuExperienceHost_cw5n1h2txyewy\explorer.exe", 1)]
    [InlineData("roblox", @"C:\Windows\ImmersiveControlPanel\SystemSettings.exe", 1)]
    [InlineData("Aevora.Tray", @"C:\Program Files\Aevora\Tray\Aevora.Tray.exe", 1)]
    [InlineData("Aevora.Agent", @"c:/program files/aevora/agent/aevora.agent.exe", 1)]
    public void NeverTouchesSystemProcessesEvenWhenListed(string name, string path, int session)
    {
        Assert.Equal(ProcessAction.Ignore, Decide(P(name, path, session), funAllowed: false));
        Assert.Equal(ProcessAction.Ignore, Decide(P(name, path, session), funAllowed: false, NoLists));
    }

    [Fact]
    public void OwnProcessAndLowPidsAreIgnored()
    {
        Assert.Equal(ProcessAction.Ignore, Decide(P("roblox", pid: 999), false));
        Assert.Equal(ProcessAction.Ignore, Decide(P("roblox", pid: 4), false));
    }

    // Spec change: an unreadable path (e.g. one longer than the agent's buffer) used to fall back to the name alone, so
    // an unlisted program was allowed; it is now classified like a program in a user-writable folder.
    [Fact]
    public void UnreadablePathIsNotProtectedAndCountsAsUserPlaced()
    {
        Assert.Equal(ProcessAction.KillBlocked, Decide(P("roblox", path: null), true));
        Assert.Equal(ProcessAction.KillFun, Decide(P("minecraft", path: null), false));
        Assert.Equal(ProcessAction.KillFun, Decide(P("notes", path: null), false));
        Assert.Equal(ProcessAction.Allow, Decide(P("notes", path: null), true));
        Assert.Equal(AppCategory.Fun, ProcessPolicy.CategoryOf(P("winword", path: null), OfficeRules, Paths, new FakeExeInfo()));
        Assert.Equal(AppCategory.Fun, ProcessPolicy.CategoryOf(P("zoom", path: null), OfficeRules, Paths, new FakeExeInfo()));
    }

    private static readonly AgentRules OfficeRules = AgentRules.Parse("""
        { "apps": { "always": ["zoom"], "study": ["winword"], "fun": ["minecraft"] }, "child_accounts": ["tobi"] }
        """);

    [Theory]
    [InlineData("winword", @"C:\Users\tobi\Downloads\winword.exe")]
    [InlineData("zoom", @"C:\Users\tobi\AppData\Local\x\Zoom.exe")]
    [InlineData("WINWORD", @"D:\WINWORD.EXE")]
    public void GameRenamedToAnAllowedNameOutsideAdminFoldersIsFun(string name, string path)
    {
        Assert.Equal(AppCategory.Fun, ProcessPolicy.CategoryOf(P(name, path), OfficeRules, Paths, new FakeExeInfo()));
        Assert.Equal(ProcessAction.KillFun, Decide(P(name, path), false, OfficeRules));
    }

    [Fact]
    public void AllowedProgramOutsideAdminFoldersIsRecognisedByItsVersionResourceNames()
    {
        const string word = @"C:\Users\tobi\AppData\Local\Office\WINWORD.EXE";
        const string zoom = @"C:\Users\tobi\AppData\Roaming\Zoom\bin\Zoom.exe";
        var exe = new FakeExeInfo(new()
        {
            [word] = new("WinWord.exe", "WinWord", Sids.Child),
            [zoom] = new(null, "Zoom.exe.mui", Sids.Child),
        });
        Assert.Equal(AppCategory.Study, ProcessPolicy.CategoryOf(P("WINWORD", word), OfficeRules, Paths, exe));
        Assert.Equal(AppCategory.Always, ProcessPolicy.CategoryOf(P("Zoom", zoom), OfficeRules, Paths, exe));
        Assert.Equal(ProcessAction.Allow, Decide(P("WINWORD", word), false, OfficeRules, exe));
    }

    [Fact]
    public void ListedNameInAnAdminPlacedProgramStillCounts()
    {
        const string word = @"C:\Program Files\Microsoft Office\root\Office16\WINWORD.EXE";
        Assert.Equal(AppCategory.Study, ProcessPolicy.CategoryOf(P("WINWORD", word), OfficeRules, Paths, new FakeExeInfo()));
        Assert.Equal(ProcessAction.Allow, Decide(P("WINWORD", word), false, OfficeRules));
    }

    [Fact]
    public void BlockedOrFunNameCountsOutsideAdminFoldersEvenWithAnAllowedVersionName()
    {
        const string path = @"C:\Users\tobi\Downloads\minecraft.exe";
        var exe = new FakeExeInfo(new() { [path] = new("WinWord.exe", "WinWord", Sids.Child) });
        Assert.Equal(AppCategory.Fun, ProcessPolicy.CategoryOf(P("minecraft", path), OfficeRules, Paths, exe));
        Assert.Equal(AppCategory.Blocked, ProcessPolicy.CategoryOf(P("WhatsApp", path), OfficeRules, Paths, exe));
    }

    [Theory]
    [InlineData(@"C:\Program Files (x86)\Steam\steamapps\common\Game\game.exe")]
    [InlineData(@"C:\Program Files\WindowsApps\Game_1.0.0.0_x64__8wekyb3d8bbwe\game.exe")]
    [InlineData(@"C:\Windows\Fonts\game.exe")]
    public void ProgramInAnAdminFolderOwnedByAStandardAccountCountsAsUserPlaced(string path)
    {
        var childOwned = new FakeExeInfo(owner: Sids.Child);
        Assert.Equal(ProcessAction.KillFun, Decide(P("game", path), false, NoLists, childOwned));
        Assert.Equal(AppCategory.Fun, ProcessPolicy.CategoryOf(P("winword", path), OfficeRules, Paths, childOwned));
        Assert.Equal(ProcessAction.KillFun, Decide(P("game", path), false, NoLists, new FakeExeInfo(owner: null)));
    }

    [Theory]
    [InlineData(Sids.TrustedInstaller)]
    [InlineData(Sids.System)]
    [InlineData(Sids.Administrators)]
    public void ProgramInAnAdminFolderOwnedByAnAdministratorOrWindowsIsAdminPlaced(string owner)
    {
        const string path = @"C:\Program Files (x86)\Steam\steamapps\common\Game\game.exe";
        Assert.Equal(ProcessAction.Allow, Decide(P("game", path), false, NoLists, new FakeExeInfo(owner: owner)));
        Assert.Equal(AppCategory.Study, ProcessPolicy.CategoryOf(P("winword", path), OfficeRules, Paths, new FakeExeInfo(owner: owner)));
    }

    [Fact]
    public void AdminOwnedFileInAUserWritableFolderIsNotAdminPlaced()
    {
        Assert.False(Paths.IsAdminPlaced(@"C:\Users\tobi\Downloads\game.exe", Sids.TrustedInstaller));
        Assert.False(Paths.IsAdminPlaced(@"C:\Windows\Temp\game.exe", Sids.System));
        Assert.True(Paths.IsAdminPlaced(@"C:\Program Files\Zoom\Zoom.exe", Sids.TrustedInstaller));
        Assert.False(Paths.IsAdminPlaced(@"C:\Program Files\Zoom\Zoom.exe", null));
    }

    [Fact]
    public void KillsBlockedAndBuiltInWhatsAppAndPhoneLink()
    {
        foreach (var name in new[] { "roblox", "WhatsApp", "WhatsApp.Root", "PhoneExperienceHost" })
            Assert.Equal(ProcessAction.KillBlocked, Decide(P(name), true));
    }

    [Fact]
    public void KillsFunOnlyWhenFunNotAllowed()
    {
        Assert.Equal(ProcessAction.Allow, Decide(P("Minecraft"), true));
        Assert.Equal(ProcessAction.KillFun, Decide(P("Minecraft"), false));
        Assert.Equal(ProcessAction.Allow, Decide(P("notepad++", @"C:\Program Files\Notepad++\notepad++.exe"), false));
    }

    [Fact]
    public void OnlyEnforcesInChildAccounts()
    {
        Assert.Equal(ProcessAction.Ignore, Decide(P("roblox", user: "parent"), true));
    }

    // With no child_accounts (missing or unreadable rules.json at start), administrators' sessions are never enforced:
    // closing the parent's programs, or a CI runner's, is worse than a child getting the defaults for a while.
    [Fact]
    public void WithoutChildListAdminSessionsAreNeverEnforced()
    {
        var defaults = new AgentRules();
        var admin = new ProcessInfo(100, "worker", 1, @"C:\actions-runner\bin\Runner.Worker.exe", "runneradmin", SessionUserIsAdmin: true);
        Assert.Equal(ProcessAction.Ignore, Decide(admin, funAllowed: false, rules: defaults));
    }

    [Fact]
    public void WithoutChildListStandardAndUnknownSessionsAreEnforced()
    {
        var defaults = new AgentRules();
        var child = new ProcessInfo(100, "game", 1, @"C:\Users\tobi\AppData\Local\game.exe", "tobi", SessionUserIsAdmin: false);
        var unknown = child with { SessionUserIsAdmin = null };
        Assert.Equal(ProcessAction.KillFun, Decide(child, funAllowed: false, rules: defaults));
        Assert.Equal(ProcessAction.KillFun, Decide(unknown, funAllowed: false, rules: defaults));
    }

    [Fact]
    public void ListedChildIsEnforcedEvenIfAdmin()
    {
        var p = new ProcessInfo(100, "roblox", 1, @"C:\Games\roblox.exe", "tobi", SessionUserIsAdmin: true);
        Assert.Equal(ProcessAction.KillBlocked, Decide(p, true));
    }

    [Fact]
    public void RenamedGameIsRecognisedByItsVersionResourceNames()
    {
        var copy = @"C:\Users\tobi\AppData\Local\x\notes.exe";
        var installed = @"C:\Program Files\Utils\notes.exe";
        var exe = new FakeExeInfo(new()
        {
            [copy] = new("RobloxPlayerBeta.exe", "RobloxPlayerBeta"),
            [installed] = new(null, "MINECRAFT.EXE.MUI"),
        });
        var rules = AgentRules.Parse("""{ "apps": { "fun": ["minecraft"], "blocked": ["robloxplayerbeta"] } }""");
        Assert.Equal(ProcessAction.KillBlocked, Decide(P("notes", copy), funAllowed: true, rules, exe));
        Assert.Equal(ProcessAction.KillFun, Decide(P("notes", installed), funAllowed: false, rules, exe));
        Assert.Equal(ProcessAction.Allow, Decide(P("notes", installed), funAllowed: false, rules));
    }

    [Theory]
    [InlineData("explorer")]
    [InlineData("taskmgr")]
    [InlineData("csrss")]
    [InlineData("Aevora.Tray")]
    [InlineData("Aevora.Agent")]
    public void GameNamedLikeASystemProgramInAUserFolderIsKilledWithNoBalance(string name)
    {
        Assert.Equal(ProcessAction.KillFun, Decide(P(name, $@"C:\Users\tobi\Downloads\{name}.exe"), false, NoLists));
        Assert.Equal(ProcessAction.KillFun, Decide(P(name, $@"C:\Games\Tray\{name}.exe"), false, NoLists));
    }

    [Theory]
    [InlineData(@"C:\Windows\Temp\game.exe")]
    [InlineData(@"C:\WINDOWS\tasks\game.exe")]
    [InlineData(@"C:\Windows\tracing\game.exe")]
    [InlineData(@"C:\Windows\System32\Tasks\game.exe")]
    [InlineData(@"C:\Windows\System32\spool\PRINTERS\game.exe")]
    [InlineData(@"C:\Windows\System32\spool\drivers\color\game.exe")]
    [InlineData(@"C:\Windows\System32\Microsoft\Crypto\RSA\MachineKeys\game.exe")]
    [InlineData(@"C:\Windows\SysWOW64\FxsTmp\game.exe")]
    [InlineData(@"C:\Windows\Registration\CRMLog\game.exe")]
    [InlineData(@"C:/Windows/System32/../Temp/game.exe")]
    public void UserWritableFoldersUnderWindowsAreNotExempt(string path)
    {
        Assert.Equal(ProcessAction.KillFun, Decide(P("game", path), false, NoLists));
        Assert.Equal(ProcessAction.KillFun, Decide(P("svchost", path), false, NoLists));
    }

    [Theory]
    [InlineData(@"C:\x\game.exe")]
    [InlineData(@"D:\game.exe")]
    [InlineData(@"C:\ProgramData\x\game.exe")]
    [InlineData(@"C:\Users\Public\game.exe")]
    [InlineData(@"C:\Windows2\game.exe")]
    [InlineData(@"C:\Program Files Games\game.exe")]
    [InlineData(@"\\server\share\game.exe")]
    public void UnlistedProgramInAUserWritableFolderIsFun(string path)
    {
        Assert.Equal(ProcessAction.KillFun, Decide(P("game", path), false, NoLists));
        Assert.Equal(ProcessAction.Allow, Decide(P("game", path), true, NoLists));
    }

    [Theory]
    [InlineData(@"C:\Windows\notepad.exe")]
    [InlineData(@"C:\Program Files\Zoom\Zoom.exe")]
    [InlineData(@"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe")]
    public void UnlistedProgramInAnAdminOnlyFolderIsAllowed(string path)
    {
        Assert.Equal(ProcessAction.Allow, Decide(P("app", path), false, NoLists));
    }

    [Fact]
    public void EmptyRootsDoNotMakeEveryUncPathAdminOnly()
    {
        var paths = new SystemPaths(Win, "", "", "");
        Assert.False(paths.IsAdminOnly(@"\\server\share\game.exe"));
        Assert.False(paths.IsAdminOnly(@"C:\Program Files\x.exe"));
        Assert.True(paths.IsAdminOnly(@"C:\Windows\x.exe"));
    }

    [Fact]
    public void MostRestrictiveMatchWins()
    {
        var rules = AgentRules.Parse("""
            { "apps": { "always": ["zoom", "calc"], "study": ["mathsapp"], "fun": ["minecraft", "calc"], "blocked": ["roblox"] } }
            """);
        Assert.Equal(AppCategory.Fun, rules.CategoryOf(["zoom", "minecraft.exe", null]));
        Assert.Equal(AppCategory.Blocked, rules.CategoryOf(["minecraft", "", "Roblox.exe.mui"]));
        Assert.Equal(AppCategory.Study, rules.CategoryOf(["zoom", "mathsapp"]));
        Assert.Equal(AppCategory.Always, rules.CategoryOf(["calc"]));
        Assert.Equal(AppCategory.Unlisted, rules.CategoryOf(["notes", null]));

        var path = @"C:\Program Files\Zoom\Zoom.exe";
        var exe = new FakeExeInfo(new() { [path] = new("Minecraft.exe", "zoom") });
        Assert.Equal(ProcessAction.KillFun, Decide(P("Zoom", path), false, rules, exe));
    }

    [Fact]
    public void AgentOverloadUsesThePathRules()
    {
        Assert.Equal(ProcessAction.KillFun, ProcessPolicy.Decide(P("game", @"C:\Windows\Temp\game.exe"), NoLists, false, 999, Win));
        Assert.Equal(ProcessAction.Ignore, ProcessPolicy.Decide(P("svchost", @"C:\Windows\System32\svchost.exe"), Rules, false, 999, Win));
    }
}

public class EngineTests
{
    private static readonly byte[] Secret = Encoding.ASCII.GetBytes("12345678901234567890");
    // Wednesday 2027-03-10 17:00 Lagos.
    private static readonly DateTimeOffset Wed5pm = new(2027, 3, 10, 17, 0, 0, TimeSpan.FromHours(1));

    private static AgentEngine Engine(IAgentStore store, int balance = 10, int used = 0, string rulesJson = "{}", IExeInfo? exe = null)
        => new(AgentRules.Parse(rulesJson), new FunLedger { Day = "2027-03-10", Balance = balance, UsedToday = used }, [], Secret, store, exe ?? new FakeExeInfo());

    private static string WrongCode(DateTimeOffset now)
    {
        var good = Enumerable.Range(-1, 3).Select(s => Codes.Totp(Secret, now.ToUnixTimeSeconds() + s * 30)).ToHashSet();
        return Enumerable.Range(0, 1000).Select(i => i.ToString("D6")).First(c => !good.Contains(c));
    }

    [Fact]
    public void UnlockRejectsWrongCodeAndAcceptsRightCode()
    {
        var store = new MemoryStore();
        var e = Engine(store, balance: 0);
        Assert.False(e.FunAllowed(Wed5pm));
        Assert.Equal("wrong_code", e.Handle(new("unlock", Code: WrongCode(Wed5pm)), Wed5pm).Error);
        Assert.Equal("wrong_code", e.Handle(new("unlock", Code: "12ab"), Wed5pm).Error);
        var ok = e.Handle(new("unlock", Code: Codes.Totp(Secret, Wed5pm.ToUnixTimeSeconds())), Wed5pm);
        Assert.True(ok.Ok);
        Assert.Equal(Wed5pm.AddMinutes(30), ok.OverrideUntil);
        Assert.True(e.FunAllowed(Wed5pm.AddMinutes(29)));
        Assert.False(e.FunAllowed(Wed5pm.AddMinutes(30)));
    }

    [Fact]
    public void FiveWrongCodesInTenMinutesLockOutForTenMinutesAndRecordTamper()
    {
        var store = new MemoryStore();
        var e = Engine(store);
        var t = Wed5pm;
        for (int i = 0; i < 4; i++) Assert.Equal("wrong_code", e.Handle(new("unlock", Code: WrongCode(t.AddMinutes(i * 2))), t.AddMinutes(i * 2)).Error);
        var fifth = e.Handle(new("unlock", Code: WrongCode(t.AddMinutes(9))), t.AddMinutes(9));
        Assert.Equal("locked_out", fifth.Error);
        Assert.Equal(t.AddMinutes(19), fifth.LockedUntil);
        Assert.Single(store.Events, ev => ev.Kind == "tamper");

        var during = t.AddMinutes(18);
        Assert.Equal("locked_out", e.Handle(new("unlock", Code: Codes.Totp(Secret, during.ToUnixTimeSeconds())), during).Error);
        var after = t.AddMinutes(19);
        Assert.True(e.Handle(new("unlock", Code: Codes.Totp(Secret, after.ToUnixTimeSeconds())), after).Ok);
    }

    [Fact]
    public void WrongCodesSpreadOverMoreThanTenMinutesDoNotLockOut()
    {
        var e = Engine(new MemoryStore());
        for (int i = 0; i < 5; i++)
        {
            var t = Wed5pm.AddMinutes(i * 3);
            Assert.Equal("wrong_code", e.Handle(new("unlock", Code: WrongCode(t)), t).Error);
        }
    }

    [Fact]
    public void ForegroundFunTimeSpendsOneMinutePerMinuteUntilBalanceIsGone()
    {
        var e = Engine(new MemoryStore(), balance: 2);
        for (int i = 0; i < 45; i++) e.AccountFun(Wed5pm, funRunning: true, TimeSpan.FromSeconds(2));
        Assert.Equal(1, e.Ledger.Balance);
        Assert.Equal(1, e.Ledger.UsedToday);
        Assert.True(e.FunAllowed(Wed5pm));
        for (int i = 0; i < 15; i++) e.AccountFun(Wed5pm, true, TimeSpan.FromSeconds(2));
        Assert.Equal(0, e.Ledger.Balance);
        Assert.False(e.FunAllowed(Wed5pm));
    }

    [Fact]
    public void DailyCapAndBedtimeStopFun()
    {
        Assert.False(Engine(new MemoryStore(), balance: 50, used: 120).FunAllowed(Wed5pm));
        var bedtime = """{ "schedule": [ { "mode": "bedtime", "days": [3], "from": "21:00", "to": "06:00" } ] }""";
        var e = Engine(new MemoryStore(), balance: 50, rulesJson: bedtime);
        Assert.True(e.FunAllowed(Wed5pm));
        Assert.False(e.FunAllowed(new DateTimeOffset(2027, 3, 10, 22, 0, 0, TimeSpan.FromHours(1))));
        Assert.False(e.FunAllowed(new DateTimeOffset(2027, 3, 11, 5, 59, 0, TimeSpan.FromHours(1))));
        Assert.Equal(ScheduleMode.Free, e.Mode(new DateTimeOffset(2027, 3, 11, 6, 0, 0, TimeSpan.FromHours(1))));
    }

    [Fact]
    public void MidnightRolloverRemovesBalanceAboveCap()
    {
        var e = Engine(new MemoryStore(), balance: 90, used: 30);
        e.RollDay(new DateTimeOffset(2027, 3, 11, 0, 0, 5, TimeSpan.FromHours(1)));
        Assert.Equal(60, e.Ledger.Balance);
        Assert.Equal(0, e.Ledger.UsedToday);
        Assert.Contains(e.Ledger.Entries, x => x.Kind == "spend" && x.Minutes == 30 && x.Reason == "rollover_expired");
    }

    private const string ChildRules = """{ "apps": { "fun": ["minecraft.exe"], "blocked": ["roblox.exe"] }, "child_accounts": ["tobi", "ada"] }""";
    private const string Win = @"C:\Windows";
    private static readonly SystemPaths Paths = new(Win, @"C:\Program Files", @"C:\Program Files (x86)", @"C:\Program Files\Aevora");
    private static readonly TimeSpan Step = AgentEngine.TickInterval;

    private static ProcessInfo Proc(string name, int session = 1, string user = "tobi", int pid = 100, string dir = @"C:\Games")
        => new(pid, name, session, $@"{dir}\{name}.exe", user);

    private static ProcessAction[] Ticks(AgentEngine e, int count, IReadOnlyList<ProcessInfo> procs, Action? beforeEach = null)
    {
        ProcessAction[] last = [];
        for (int i = 0; i < count; i++) { beforeEach?.Invoke(); last = e.Tick(Wed5pm, Step, procs, 999, Paths); }
        return last;
    }

    [Fact]
    public void SpendsWheneverAnyFunAppRunsInAnyChildSession()
    {
        // Spec change: fun time is charged whenever a fun app runs, in any child session, not only when it is in front.
        var e = Engine(new MemoryStore(), rulesJson: ChildRules);
        Ticks(e, 30, [Proc("notepad", dir: @"C:\Program Files\Notepad"), Proc("minecraft", session: 3, user: "ada")]);
        Assert.Equal(9, e.Ledger.Balance);
        Assert.Equal(1, e.Ledger.UsedToday);

        Ticks(e, 30, [Proc("notepad", dir: @"C:\Program Files\Notepad"), Proc("minecraft", user: "parent")]);
        Assert.Equal(9, e.Ledger.Balance);
    }

    [Fact]
    public void FakeForegroundReportDoesNotStopSpending()
    {
        var e = Engine(new MemoryStore(), rulesJson: ChildRules);
        Ticks(e, 30, [Proc("minecraft")], () => Assert.True(e.Handle(new("foreground", Process: "WINWORD"), Wed5pm).Ok));
        Assert.Equal(9, e.Ledger.Balance);
        Assert.Equal(1, e.Ledger.UsedToday);
    }

    [Fact]
    public void SleepIsNotChargedAsFunTime()
    {
        var e = Engine(new MemoryStore(), rulesJson: ChildRules);
        e.Tick(Wed5pm, TimeSpan.FromHours(1), [Proc("minecraft")], 999, Paths);
        Assert.Equal(10, e.Ledger.Balance);
        Assert.Equal(0, e.Ledger.UsedToday);
    }

    [Fact]
    public void SaveFailuresStillKillAndKeepSpendingUntilTheStoreRecovers()
    {
        var store = new FlakyStore();
        var e = new AgentEngine(AgentRules.Parse(ChildRules), new FunLedger { Day = "2027-03-10", Balance = 1 }, [], Secret, store, new FakeExeInfo());
        ProcessInfo[] procs = [Proc("minecraft", pid: 101), Proc("roblox", pid: 102)];

        var first = e.Tick(Wed5pm, Step, procs, 999, Paths);
        Assert.Equal(new[] { ProcessAction.Allow, ProcessAction.KillBlocked }, first);
        var last = Ticks(e, 29, procs);
        Assert.Equal(new[] { ProcessAction.KillFun, ProcessAction.KillBlocked }, last);
        Assert.Equal(0, e.Ledger.Balance);
        Assert.Equal(1, e.Ledger.UsedToday);
        e.RecordEvent(new(Wed5pm, "test", "while locked"));
        Assert.True(e.Handle(new("ask_more_time", Minutes: 15), Wed5pm).Ok);
        Assert.Null(store.SavedLedger);
        Assert.Empty(store.Events);
        Assert.Empty(store.Requests);

        store.Fail = false;
        Assert.Equal(new[] { ProcessAction.KillFun, ProcessAction.KillBlocked }, e.Tick(Wed5pm, Step, procs, 999, Paths));
        Assert.Equal<(int, int)?>((0, 1), store.SavedLedger);
        Assert.Equal("test", store.Events.Single().Kind);
        Assert.Equal(15, store.Requests.Single().Minutes);
    }

    [Fact]
    public void AskForMoreTimeIsRecordedAndCapped()
    {
        var store = new MemoryStore();
        var e = Engine(store);
        Assert.True(e.Handle(new("ask_more_time", Minutes: 30, Note: "homework done"), Wed5pm).Ok);
        Assert.Equal(30, store.Requests.Single().Minutes);
        Assert.Equal("bad_request", e.Handle(new("ask_more_time", Minutes: 0), Wed5pm).Error);
        for (int i = 1; i < AgentEngine.MaxPendingRequests; i++) e.Handle(new("ask_more_time", Minutes: 5), Wed5pm);
        Assert.Equal("too_many_requests", e.Handle(new("ask_more_time", Minutes: 5), Wed5pm).Error);
    }

    [Fact]
    public void RenamedGameSpendsFunTime()
    {
        // Minecraft installed under another name in an admin-only folder: only its version resource gives it away.
        const string path = @"C:\Program Files\Tools\notes.exe";
        var exe = new FakeExeInfo(new() { [path] = new("Minecraft.exe", "minecraft") });
        var e = Engine(new MemoryStore(), balance: 1, rulesJson: ChildRules, exe: exe);
        var last = Ticks(e, 30, [new ProcessInfo(100, "notes", 1, path, "tobi")]);
        Assert.Equal(0, e.Ledger.Balance);
        Assert.Equal(1, e.Ledger.UsedToday);
        Assert.Equal(ProcessAction.KillFun, last.Single());
    }

    [Fact]
    public void UnlistedProgramInAUserFolderSpendsFunTime()
    {
        var e = Engine(new MemoryStore(), rulesJson: ChildRules);
        Ticks(e, 30, [Proc("thing", dir: @"C:\Users\tobi\Downloads")]);
        Assert.Equal(9, e.Ledger.Balance);
        Assert.Equal(1, e.Ledger.UsedToday);
    }

    [Fact]
    public void GameRenamedToAStudyAppInAUserFolderSpendsFunTime()
    {
        var e = Engine(new MemoryStore(), rulesJson: """{ "apps": { "study": ["winword"] }, "child_accounts": ["tobi"] }""");
        Ticks(e, 30, [Proc("winword", dir: @"C:\Users\tobi\Downloads")]);
        Assert.Equal(9, e.Ledger.Balance);
        Assert.Equal(1, e.Ledger.UsedToday);
    }

    [Fact]
    public void UnlistedProgramInProgramFilesDoesNotSpendFunTime()
    {
        var e = Engine(new MemoryStore(), rulesJson: ChildRules);
        var last = Ticks(e, 30, [Proc("thing", dir: @"C:\Program Files\Thing")]);
        Assert.Equal(10, e.Ledger.Balance);
        Assert.Equal(0, e.Ledger.UsedToday);
        Assert.Equal(ProcessAction.Allow, last.Single());
    }

    [Fact]
    public void VersionInfoIsReadOncePerExecutableAcrossTicks()
    {
        var exe = new FakeExeInfo(new() { [@"C:\Games\minecraft.exe"] = new("Minecraft.exe", null) });
        var e = Engine(new MemoryStore(), rulesJson: ChildRules, exe: exe);
        Ticks(e, 30, [Proc("minecraft", pid: 101), Proc("minecraft", session: 3, user: "ada", pid: 102)]);
        Assert.Equal(1, exe.Reads);
    }

    [Fact]
    public void CachedVersionInfoIsReadAgainWhenTheFileChangesAndFailedReadsAreRetried()
    {
        var stamp = new DateTime(2027, 1, 1, 0, 0, 0, DateTimeKind.Utc);
        var inner = new FakeExeInfo(new() { [@"C:\Games\a.exe"] = new("a.exe", "a", Sids.TrustedInstaller) }, owner: null);
        var cache = new CachingExeInfo(inner, _ => stamp);
        // The owner is cached with the names.
        Assert.Equal(Sids.TrustedInstaller, cache.Read(@"C:\Games\a.exe")?.OwnerSid);
        cache.Read(@"C:\Games\a.exe");
        cache.Read(@"C:\GAMES\A.EXE");
        Assert.Equal(1, inner.Reads);
        stamp = stamp.AddMinutes(1);
        Assert.Equal("a.exe", cache.Read(@"C:\Games\a.exe")?.OriginalFilename);
        Assert.Equal(2, inner.Reads);
        Assert.Null(cache.Read(@"C:\Games\locked.exe"));
        Assert.Null(cache.Read(@"C:\Games\locked.exe"));
        Assert.Equal(4, inner.Reads);
    }

    [Fact]
    public void BedtimeAndDayRolloverFollowTheRulesZoneNotThePcZone()
    {
        // A standard account can change the Windows time zone; Tokyo is 8 hours ahead of Lagos.
        var oldTz = Environment.GetEnvironmentVariable("TZ");
        Environment.SetEnvironmentVariable("TZ", "Asia/Tokyo");
        TimeZoneInfo.ClearCachedData();
        try
        {
            // TZ only moves the local zone on Linux/macOS; on Windows CI the PC zone (UTC) still differs from Lagos.
            if (!OperatingSystem.IsWindows()) Assert.Equal(TimeSpan.FromHours(9), TimeZoneInfo.Local.BaseUtcOffset);
            var bedtime = """{ "schedule": [ { "mode": "bedtime", "days": [3], "from": "21:00", "to": "06:00" } ] }""";
            var e = Engine(new MemoryStore(), balance: 90, used: 30, rulesJson: bedtime);
            var wed10pm = new DateTimeOffset(2027, 3, 10, 22, 0, 0, TimeSpan.FromHours(1));   // Thursday 06:00 in Tokyo
            Assert.Equal(ScheduleMode.Bedtime, e.Mode(wed10pm));
            Assert.False(e.FunAllowed(wed10pm));
            Assert.Equal(ScheduleMode.Free, e.Mode(Wed5pm));                                  // Thursday 01:00 in Tokyo
            Assert.True(e.FunAllowed(Wed5pm));

            e.RollDay(new DateTimeOffset(2027, 3, 10, 23, 59, 0, TimeSpan.FromHours(1)));   // Thursday 07:59 in Tokyo
            Assert.Equal("2027-03-10", e.Ledger.Day);
            Assert.Equal(30, e.Ledger.UsedToday);
            e.RollDay(new DateTimeOffset(2027, 3, 11, 0, 0, 5, TimeSpan.FromHours(1)));
            Assert.Equal("2027-03-11", e.Ledger.Day);
            Assert.Equal(0, e.Ledger.UsedToday);
        }
        finally
        {
            Environment.SetEnvironmentVariable("TZ", oldTz);
            TimeZoneInfo.ClearCachedData();
        }
    }

    [Fact]
    public void TimeZoneComesFromRulesWithAFixedPlusOneFallback()
    {
        Assert.Equal("Africa/Lagos", AgentRules.Parse("{}").TimeZone);
        Assert.Equal("Africa/Lagos", AgentRules.Parse("""{ "time_zone": null }""").TimeZone);
        Assert.Equal(TimeSpan.FromHours(1), AgentRules.Parse("{}").Zone.GetUtcOffset(Wed5pm));
        Assert.Equal(TimeSpan.FromHours(9), AgentRules.Parse("""{ "time_zone": "Asia/Tokyo" }""").Zone.GetUtcOffset(Wed5pm));
        Assert.Same(AgentRules.FallbackZone, AgentRules.Parse("""{ "time_zone": "Mars/Olympus_Mons" }""").Zone);
        Assert.Equal(TimeSpan.FromHours(1), AgentRules.FallbackZone.GetUtcOffset(Wed5pm));
    }

    [Theory]
    [InlineData("""{ "apps": null, "child_accounts": null, "schedule": null, "blocked_domains": null, "fun": null, "time_zone": null }""", ProcessAction.Allow)]
    [InlineData("""{ "apps": { "always": null, "study": null, "fun": null, "blocked": [null, "roblox"] }, "child_accounts": [null, "tobi"], "schedule": [null, { "mode": null, "days": null, "from": null, "to": null }], "blocked_domains": [null] }""", ProcessAction.KillBlocked)]
    public void NullsInRulesAreTreatedAsMissingAndEnforcementKeepsWorking(string json, ProcessAction roblox)
    {
        var rules = AgentRules.Parse(json);
        var e = new AgentEngine(rules, new FunLedger { Day = "2027-03-10", Balance = 10 }, [], Secret, new MemoryStore(), new FakeExeInfo());
        var actions = e.Tick(Wed5pm, Step, [Proc("whatsapp", pid: 101), Proc("roblox", pid: 102)], 999, Paths);
        Assert.Equal(new[] { ProcessAction.KillBlocked, roblox }, actions);
        Assert.Equal("free", e.Status(Wed5pm).Mode);
        Assert.Contains("web.whatsapp.com", HostsFile.Apply("", AgentRules.BuiltInBlockedDomains.Concat(rules.BlockedDomains)));
    }

    [Fact]
    public void AnyStoreExceptionIsReportedOnceAndNeverSkipsKills()
    {
        var store = new BrokenStore();
        var e = Engine(store, balance: 1, rulesJson: ChildRules);
        var errors = new List<Exception>();
        e.StoreError += errors.Add;
        ProcessInfo[] procs = [Proc("minecraft", pid: 101), Proc("roblox", pid: 102)];

        Assert.Equal(new[] { ProcessAction.KillFun, ProcessAction.KillBlocked }, Ticks(e, 30, procs));
        Assert.Equal(0, e.Ledger.Balance);
        e.RecordEvent(new(Wed5pm, "test", "while broken"));
        Assert.Equal(new[] { ProcessAction.KillFun, ProcessAction.KillBlocked }, Ticks(e, 1, procs));
        Assert.IsType<InvalidOperationException>(Assert.Single(errors));
        Assert.Equal(0, store.LedgerSaves);

        store.Fail = false;
        Assert.Equal(new[] { ProcessAction.KillFun, ProcessAction.KillBlocked }, Ticks(e, 1, procs));
        Assert.Equal(1, store.LedgerSaves);
        Assert.Equal("test", store.Events.Single().Kind);
    }
}

public class HostsAndProtocolTests
{
    [Fact]
    public void HostsBlockIsReplacedNotDuplicatedAndKeepsUserLines()
    {
        var original = "127.0.0.1 localhost\r\n";
        var once = HostsFile.Apply(original, ["web.whatsapp.com", "bad domain; rm", "Example.COM"]);
        Assert.Contains("0.0.0.0 web.whatsapp.com", once);
        Assert.Contains("0.0.0.0 example.com", once);
        Assert.DoesNotContain("bad domain", once);
        Assert.StartsWith("127.0.0.1 localhost", once);
        Assert.Equal(once, HostsFile.Apply(once, ["web.whatsapp.com", "example.com"]));
    }

    [Fact]
    public async Task PipeMessagesRoundTripAndOverlongLinesAreRejected()
    {
        var ms = new MemoryStream();
        await PipeProtocol.WriteAsync(ms, new PipeRequest("unlock", Code: "123456"), default);
        ms.Position = 0;
        Assert.Equal(new PipeRequest("unlock", Code: "123456"), await PipeProtocol.ReadAsync<PipeRequest>(ms, default));

        var big = new MemoryStream(Encoding.UTF8.GetBytes(new string('x', PipeProtocol.MaxMessageBytes + 10) + "\n"));
        Assert.Null(await PipeProtocol.ReadAsync<PipeRequest>(big, default));
    }
}
