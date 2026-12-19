#!/usr/bin/env python3
"""Writes a small Xcode project (objectVersion 77, synchronized folders) with a shared scheme.

The runner's and Lantern's projects come from it; with synchronized folders, adding a Swift file needs no rerun.

usage (from ios/): python3 scripts/make-xcodeproj.py scripts/runner.json
spec: {"dir": "Runner" (from ios/), "name": "ProbeRunner", "package": "..",
       "targets": [{"name": "ProbeRunner", "kind": "uitest"|"app", "folder": "ProbeRunner",
                    "bundleId": "...", "products": ["AnateroProbeKit"], "settings": {...}}]}
"""
import hashlib, json, os, sys

spec = json.load(open(sys.argv[1]))
name = spec["name"]
n = 0
def uid(tag):
    return hashlib.md5(f"{name}:{tag}".encode()).hexdigest()[:24].upper()

def q(v):
    s = str(v)
    if s and all(c.isalnum() or c in "._/$" for c in s) and not s[0].isdigit() or s.isdigit():
        return s
    return '"' + s.replace('\\', '\\\\').replace('"', '\\"') + '"'

def settings(d, indent="\t\t\t\t"):
    out = []
    for k in sorted(d):
        v = d[k]
        if isinstance(v, list):
            out.append(f"{indent}{k} = (\n" + "".join(f"{indent}\t{q(x)},\n" for x in v) + f"{indent});")
        else:
            out.append(f"{indent}{k} = {q(v)};")
    return "\n".join(out)

project_common = {
    "ALWAYS_SEARCH_USER_PATHS": "NO", "CLANG_ENABLE_MODULES": "YES", "ENABLE_STRICT_OBJC_MSGSEND": "YES",
    "GCC_NO_COMMON_BLOCKS": "YES", "IPHONEOS_DEPLOYMENT_TARGET": "17.0", "SDKROOT": "iphoneos",
    "SWIFT_VERSION": "5.0", "ENABLE_USER_SCRIPT_SANDBOXING": "YES", "MTL_FAST_MATH": "YES",
}
project_debug = dict(project_common, **{
    "DEBUG_INFORMATION_FORMAT": "dwarf", "ENABLE_TESTABILITY": "YES", "GCC_OPTIMIZATION_LEVEL": "0",
    "ONLY_ACTIVE_ARCH": "YES", "SWIFT_ACTIVE_COMPILATION_CONDITIONS": "DEBUG $(inherited)",
    "SWIFT_OPTIMIZATION_LEVEL": "-Onone", "GCC_PREPROCESSOR_DEFINITIONS": ["DEBUG=1", "$(inherited)"],
})
project_release = dict(project_common, **{
    "DEBUG_INFORMATION_FORMAT": "dwarf-with-dsym", "ENABLE_NS_ASSERTIONS": "NO", "SWIFT_COMPILATION_MODE": "wholemodule",
    "VALIDATE_PRODUCT": "YES",
})

objs = {}
def obj(key, text):
    objs.setdefault(key, []).append(text)

pkg = uid("package")
proj = uid("project")
main_group = uid("main")
products_group = uid("products")
target_ids = []
product_refs = []
groups = []
for t in spec["targets"]:
    tn = t["name"]
    tid, prod, sync = uid(tn + ":target"), uid(tn + ":product"), uid(tn + ":sync")
    src, fw, res = uid(tn + ":src"), uid(tn + ":fw"), uid(tn + ":res")
    cl, dbg, rel = uid(tn + ":cl"), uid(tn + ":debug"), uid(tn + ":release")
    target_ids.append((tid, tn))
    ext = "app" if t["kind"] == "app" else "xctest"
    ftype = "wrapper.application" if t["kind"] == "app" else "wrapper.cfbundle"
    ptype = "com.apple.product-type.application" if t["kind"] == "app" else "com.apple.product-type.bundle.ui-testing"
    obj("PBXFileReference", f"\t\t{prod} /* {tn}.{ext} */ = {{isa = PBXFileReference; explicitFileType = {ftype}; includeInIndex = 0; path = {tn}.{ext}; sourceTree = BUILT_PRODUCTS_DIR; }};")
    product_refs.append((prod, f"{tn}.{ext}"))
    obj("PBXFileSystemSynchronizedRootGroup", f"\t\t{sync} /* {t['folder']} */ = {{isa = PBXFileSystemSynchronizedRootGroup; path = {q(t['folder'])}; sourceTree = \"<group>\"; }};")
    groups.append((sync, t["folder"]))
    files = []
    deps = []
    for p in t.get("products", []):
        bf, dep = uid(tn + ":bf:" + p), uid(tn + ":dep:" + p)
        obj("PBXBuildFile", f"\t\t{bf} /* {p} in Frameworks */ = {{isa = PBXBuildFile; productRef = {dep} /* {p} */; }};")
        obj("XCSwiftPackageProductDependency", f"\t\t{dep} /* {p} */ = {{\n\t\t\tisa = XCSwiftPackageProductDependency;\n\t\t\tpackage = {pkg};\n\t\t\tproductName = {p};\n\t\t}};")
        files.append(bf)
        deps.append(dep)
    obj("PBXFrameworksBuildPhase", f"\t\t{fw} /* Frameworks */ = {{\n\t\t\tisa = PBXFrameworksBuildPhase;\n\t\t\tbuildActionMask = 2147483647;\n\t\t\tfiles = (\n" + "".join(f"\t\t\t\t{f},\n" for f in files) + "\t\t\t);\n\t\t\trunOnlyForDeploymentPostprocessing = 0;\n\t\t};")
    obj("PBXSourcesBuildPhase", f"\t\t{src} /* Sources */ = {{\n\t\t\tisa = PBXSourcesBuildPhase;\n\t\t\tbuildActionMask = 2147483647;\n\t\t\tfiles = (\n\t\t\t);\n\t\t\trunOnlyForDeploymentPostprocessing = 0;\n\t\t}};")
    obj("PBXResourcesBuildPhase", f"\t\t{res} /* Resources */ = {{\n\t\t\tisa = PBXResourcesBuildPhase;\n\t\t\tbuildActionMask = 2147483647;\n\t\t\tfiles = (\n\t\t\t);\n\t\t\trunOnlyForDeploymentPostprocessing = 0;\n\t\t}};")
    obj("PBXNativeTarget", f"""\t\t{tid} /* {tn} */ = {{
\t\t\tisa = PBXNativeTarget;
\t\t\tbuildConfigurationList = {cl};
\t\t\tbuildPhases = (
\t\t\t\t{src},
\t\t\t\t{fw},
\t\t\t\t{res},
\t\t\t);
\t\t\tbuildRules = (
\t\t\t);
\t\t\tdependencies = (
\t\t\t);
\t\t\tfileSystemSynchronizedGroups = (
\t\t\t\t{sync},
\t\t\t);
\t\t\tname = {q(tn)};
\t\t\tpackageProductDependencies = (
""" + "".join(f"\t\t\t\t{d},\n" for d in deps) + f"""\t\t\t);
\t\t\tproductName = {q(tn)};
\t\t\tproductReference = {prod};
\t\t\tproductType = "{ptype}";
\t\t}};""")
    base = {
        "CODE_SIGN_STYLE": "Automatic", "CODE_SIGN_IDENTITY": "-", "CURRENT_PROJECT_VERSION": "1", "MARKETING_VERSION": "1.0",
        "GENERATE_INFOPLIST_FILE": "YES", "PRODUCT_BUNDLE_IDENTIFIER": t["bundleId"], "PRODUCT_NAME": "$(TARGET_NAME)",
        "SWIFT_EMIT_LOC_STRINGS": "YES", "TARGETED_DEVICE_FAMILY": "1,2", "SWIFT_VERSION": "5.0",
    }
    if t["kind"] == "app":
        base.update({
            "INFOPLIST_KEY_UIApplicationSceneManifest_Generation": "YES", "INFOPLIST_KEY_UILaunchScreen_Generation": "YES",
            "INFOPLIST_KEY_UISupportedInterfaceOrientations": "UIInterfaceOrientationPortrait",
            "LD_RUNPATH_SEARCH_PATHS": ["$(inherited)", "@executable_path/Frameworks"],
            "ENABLE_PREVIEWS": "YES",
        })
    else:
        base.update({"LD_RUNPATH_SEARCH_PATHS": ["$(inherited)", "@executable_path/Frameworks", "@loader_path/Frameworks"]})
    base.update(t.get("settings", {}))
    for cid, cname in ((dbg, "Debug"), (rel, "Release")):
        obj("XCBuildConfiguration", f"\t\t{cid} /* {cname} */ = {{\n\t\t\tisa = XCBuildConfiguration;\n\t\t\tbuildSettings = {{\n{settings(base)}\n\t\t\t}};\n\t\t\tname = {cname};\n\t\t}};")
    obj("XCConfigurationList", f"\t\t{cl} = {{\n\t\t\tisa = XCConfigurationList;\n\t\t\tbuildConfigurations = (\n\t\t\t\t{dbg},\n\t\t\t\t{rel},\n\t\t\t);\n\t\t\tdefaultConfigurationIsVisible = 0;\n\t\t\tdefaultConfigurationName = Release;\n\t\t}};")

pcl, pdbg, prel = uid("p:cl"), uid("p:debug"), uid("p:release")
for cid, cname, s in ((pdbg, "Debug", project_debug), (prel, "Release", project_release)):
    obj("XCBuildConfiguration", f"\t\t{cid} /* {cname} */ = {{\n\t\t\tisa = XCBuildConfiguration;\n\t\t\tbuildSettings = {{\n{settings(s)}\n\t\t\t}};\n\t\t\tname = {cname};\n\t\t}};")
obj("XCConfigurationList", f"\t\t{pcl} = {{\n\t\t\tisa = XCConfigurationList;\n\t\t\tbuildConfigurations = (\n\t\t\t\t{pdbg},\n\t\t\t\t{prel},\n\t\t\t);\n\t\t\tdefaultConfigurationIsVisible = 0;\n\t\t\tdefaultConfigurationName = Release;\n\t\t}};")
obj("PBXGroup", f"\t\t{main_group} = {{\n\t\t\tisa = PBXGroup;\n\t\t\tchildren = (\n" + "".join(f"\t\t\t\t{g},\n" for g, _ in groups) + f"\t\t\t\t{products_group},\n\t\t\t);\n\t\t\tsourceTree = \"<group>\";\n\t\t}};")
obj("PBXGroup", f"\t\t{products_group} /* Products */ = {{\n\t\t\tisa = PBXGroup;\n\t\t\tchildren = (\n" + "".join(f"\t\t\t\t{p},\n" for p, _ in product_refs) + "\t\t\t);\n\t\t\tname = Products;\n\t\t\tsourceTree = \"<group>\";\n\t\t};")
obj("XCLocalSwiftPackageReference", f"\t\t{pkg} = {{\n\t\t\tisa = XCLocalSwiftPackageReference;\n\t\t\trelativePath = {q(spec['package'])};\n\t\t}};")
obj("PBXProject", f"""\t\t{proj} /* Project object */ = {{
\t\t\tisa = PBXProject;
\t\t\tattributes = {{
\t\t\t\tBuildIndependentTargetsInParallel = 1;
\t\t\t\tLastSwiftUpdateCheck = 2600;
\t\t\t\tLastUpgradeCheck = 2600;
\t\t\t}};
\t\t\tbuildConfigurationList = {pcl};
\t\t\tdevelopmentRegion = en;
\t\t\thasScannedForEncodings = 0;
\t\t\tknownRegions = (
\t\t\t\ten,
\t\t\t\tBase,
\t\t\t);
\t\t\tmainGroup = {main_group};
\t\t\tminimizedProjectReferenceProxies = 1;
\t\t\tpackageReferences = (
\t\t\t\t{pkg},
\t\t\t);
\t\t\tpreferredProjectObjectVersion = 77;
\t\t\tproductRefGroup = {products_group};
\t\t\tprojectDirPath = "";
\t\t\tprojectRoot = "";
\t\t\ttargets = (
""" + "".join(f"\t\t\t\t{t},\n" for t, _ in target_ids) + """\t\t\t);
\t\t};""")

order = ["PBXBuildFile", "PBXFileReference", "PBXFileSystemSynchronizedRootGroup", "PBXFrameworksBuildPhase", "PBXGroup",
         "PBXNativeTarget", "PBXProject", "PBXResourcesBuildPhase", "PBXSourcesBuildPhase", "XCBuildConfiguration",
         "XCConfigurationList", "XCLocalSwiftPackageReference", "XCSwiftPackageProductDependency"]
body = "// !$*UTF8*$!\n{\n\tarchiveVersion = 1;\n\tclasses = {\n\t};\n\tobjectVersion = 77;\n\tobjects = {\n"
for sec in order:
    if sec in objs:
        body += f"\n/* Begin {sec} section */\n" + "\n".join(objs[sec]) + f"\n/* End {sec} section */\n"
body += f"\t}};\n\trootObject = {proj} /* Project object */;\n}}\n"

pdir = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", spec["dir"], f"{name}.xcodeproj")
os.makedirs(os.path.join(pdir, "xcshareddata", "xcschemes"), exist_ok=True)
open(os.path.join(pdir, "project.pbxproj"), "w").write(body)

# One shared scheme per project, named after it: builds the first target, tests the UI test targets.
first = spec["targets"][0]
def ref(t):
    ext = "app" if t["kind"] == "app" else "xctest"
    return f'''<BuildableReference
               BuildableIdentifier = "primary"
               BlueprintIdentifier = "{uid(t['name'] + ':target')}"
               BuildableName = "{t['name']}.{ext}"
               BlueprintName = "{t['name']}"
               ReferencedContainer = "container:{name}.xcodeproj">
            </BuildableReference>'''
testables = "".join(f'''
         <TestableReference skipped = "NO">
            {ref(t)}
         </TestableReference>''' for t in spec["targets"] if t["kind"] == "uitest")
apps = [t for t in spec["targets"] if t["kind"] == "app"]
launch = f'''
      <BuildableProductRunnable runnableDebuggingMode = "0">
         {ref(apps[0])}
      </BuildableProductRunnable>''' if apps else ""
scheme = f'''<?xml version="1.0" encoding="UTF-8"?>
<Scheme LastUpgradeVersion = "2600" version = "1.7">
   <BuildAction parallelizeBuildables = "YES" buildImplicitDependencies = "YES">
      <BuildActionEntries>
         <BuildActionEntry buildForTesting = "YES" buildForRunning = "YES" buildForProfiling = "YES" buildForArchiving = "YES" buildForAnalyzing = "YES">
            {ref(first)}
         </BuildActionEntry>
      </BuildActionEntries>
   </BuildAction>
   <TestAction buildConfiguration = "Debug" selectedDebuggerIdentifier = "Xcode.DebuggerFoundation.Debugger.LLDB" selectedLauncherIdentifier = "Xcode.DebuggerFoundation.Launcher.LLDB" shouldUseLaunchSchemeArgsEnv = "YES">
      <Testables>{testables}
      </Testables>
   </TestAction>
   <LaunchAction buildConfiguration = "Debug" selectedDebuggerIdentifier = "Xcode.DebuggerFoundation.Debugger.LLDB" selectedLauncherIdentifier = "Xcode.DebuggerFoundation.Launcher.LLDB" launchStyle = "0" useCustomWorkingDirectory = "NO" ignoresPersistentStateOnLaunch = "NO" debugDocumentVersioning = "YES" debugServiceExtension = "internal" allowLocationSimulation = "YES">{launch}
   </LaunchAction>
   <ProfileAction buildConfiguration = "Release" shouldUseLaunchSchemeArgsEnv = "YES" savedToolIdentifier = "" useCustomWorkingDirectory = "NO" debugDocumentVersioning = "YES">
   </ProfileAction>
   <AnalyzeAction buildConfiguration = "Debug">
   </AnalyzeAction>
   <ArchiveAction buildConfiguration = "Release" revealArchiveInOrganizer = "YES">
   </ArchiveAction>
</Scheme>
'''
open(os.path.join(pdir, "xcshareddata", "xcschemes", f"{name}.xcscheme"), "w").write(scheme)
print(pdir)
