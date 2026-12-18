using System;
using System.Collections.Generic;
using System.IO;
using System.Runtime.InteropServices;

namespace LaserBridge
{
    internal sealed partial class Program
    {
        [UnmanagedFunctionPointer(CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
        private delegate int RenameEntity(string name, string newName);

        [UnmanagedFunctionPointer(CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
        private delegate int SaveEntityLibrary(string path);

        private static void DispatchMigration(object id, string cmd, Dictionary<string, object> parameters)
        {
            bool ready;
            EnsureReady(id, out ready);
            if (!ready) return;
            if (cmd == "migrationRename")
            {
                var rename = Ezd.Bind<RenameEntity>(s_module, "lmc1_ChangeEntName");
                if (rename == null) throw new InvalidOperationException("lmc1_ChangeEntName is unavailable");
                CheckMigration(rename(GetString(parameters, "name"), GetString(parameters, "newName")),
                    "lmc1_ChangeEntName");
                RespondOk(id, null);
                return;
            }
            if (cmd == "migrationSave")
            {
                var save = Ezd.Bind<SaveEntityLibrary>(s_module, "lmc1_SaveEntLibToFile");
                if (save == null) throw new InvalidOperationException("lmc1_SaveEntLibToFile is unavailable");
                string path = GetString(parameters, "path");
                if (String.IsNullOrWhiteSpace(path) || File.Exists(path))
                    throw new IOException("A new output path is required");
                CheckMigration(save(path), "lmc1_SaveEntLibToFile");
                RespondOk(id, null);
                return;
            }

            var snapshot = EnumerateEntities();
            var getPen = Ezd.Bind<Lmc1GetPenNumberFromEnt>(s_module, "lmc1_GetPenNumberFromEnt");
            if (getPen == null || s_getEntSize == null)
                throw new InvalidOperationException("The SDK cannot read entity bounds and pen");
            foreach (Dictionary<string, object> entity in (List<object>)snapshot["entities"])
            {
                string name = (string)entity["name"];
                double minX, minY, maxX, maxY, z;
                CheckMigration(s_getEntSize(name, out minX, out minY, out maxX, out maxY, out z),
                    "lmc1_GetEntSize: " + name);
                int pen = getPen(name);
                if (pen < 0 || pen > 255) throw new InvalidOperationException("Invalid pen: " + name);
                entity["bounds"] = new double[] {minX, minY, maxX, maxY, z};
                entity["pen"] = pen;
            }
            RespondOk(id, snapshot);
        }

        private static void CheckMigration(int rc, string operation)
        {
            if (rc != 0) throw new InvalidOperationException(operation + ": " + Ezd.Message(rc) + " (" + rc + ")");
        }
    }
}
