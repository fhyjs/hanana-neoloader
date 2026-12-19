package org.eu.hanana.reimu.hnn.neoloader.core;

import net.fabricmc.loader.impl.FormattedException;
import net.fabricmc.loader.impl.game.GameProvider;
import net.fabricmc.loader.impl.game.LibClassifier;
import net.fabricmc.loader.impl.game.patch.GameTransformer;
import net.fabricmc.loader.impl.launch.FabricLauncher;
import net.fabricmc.loader.impl.metadata.BuiltinModMetadata;
import net.fabricmc.loader.impl.util.Arguments;
import net.fabricmc.loader.impl.util.log.Log;
import net.fabricmc.loader.impl.util.log.LogCategory;
import org.eu.hanana.reimu.hnn.neoloader.app.AppLibrary;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;

public class Provider implements GameProvider {
    public Path app_jar;
    public Arguments arguments;
    private static Provider Instance;
    private static final Set<BuiltinTransform> TRANSFORM_WIDENALL_STRIPENV_CLASSTWEAKS = EnumSet.of(BuiltinTransform.WIDEN_ALL_PACKAGE_ACCESS, BuiltinTransform.STRIP_ENVIRONMENT, BuiltinTransform.CLASS_TWEAKS);
    public static Provider getInstance() {
        return Instance;
    }
    public Provider(){
        Instance = this;
    }
    private final GameTransformer transformer = new GameTransformer(
            new MainPatch(),
            new RunPatch()
    );
    @Override
    public String getGameId() {
        return "hanana";
    }

    @Override
    public String getGameName() {
        return "hanana";
    }

    @Override
    public String getRawGameVersion() {
        return "1.0.0";
    }

    @Override
    public String getNormalizedGameVersion() {
        return "1.0.0";
    }

    @Override
    public Collection<BuiltinMod> getBuiltinMods() {
        BuiltinMod mod = new BuiltinMod(List.of(app_jar), new BuiltinModMetadata.Builder("app", getRawGameVersion()).build());

        return Arrays.asList(mod);
    }

    @Override
    public String getEntrypoint() {
        return "org.eu.hanana.reimu.hnnapp.FabricMain";
    }

    @Override
    public Path getLaunchDirectory() {
        return Path.of(".");
    }

    @Override
    public boolean requiresUrlClassLoader() {
        return true;
    }

    @Override
    public Set<BuiltinTransform> getBuiltinTransforms(String s) {
        return TRANSFORM_WIDENALL_STRIPENV_CLASSTWEAKS;
    }

    @Override
    public boolean isEnabled() {
        return true;
    }

    @Override
    public boolean locateGame(FabricLauncher launcher, String[] args) {

        arguments = new Arguments();
        arguments.parse(args);

        app_jar= Path.of(arguments.getOrDefault("appjar","./hanana_app-1.0-SNAPSHOT-all.jar"));
        return app_jar.toFile().exists();
    }

    @Override
    public void initialize(FabricLauncher launcher) {
        transformer.locateEntrypoints(launcher, Collections.singletonList(app_jar));
    }

    @Override
    public GameTransformer getEntrypointTransformer() {
        return transformer;
    }

    @Override
    public void unlockClassPath(FabricLauncher launcher) {
        try {
            /*
            Object result;
            Class<?> loaderLib;
            loaderLib = Class.forName("net.fabricmc.loader.impl.game.LoaderLibrary");
            var method = loaderLib.getMethod("values");
            method.trySetAccessible();
            result = method.invoke(null);
            var libraryListLength = Array.getLength(result);
            var libraryPathList = new ArrayList<Path>();
            for (int i = 0; i < libraryListLength; i++) {
                var o = Array.get(result,i);
                Field path = loaderLib.getDeclaredField("path");
                path.trySetAccessible();
                Object o1 = path.get(o);
                if (o1!=null) {
                    libraryPathList.add((Path) o1);
                    Log.debug(LogCategory.GAME_PROVIDER,o1.toString());
                }
            }
            libraryPathList.add(UrlUtil.getCodeSource(this.getClass()));
            launcher.setValidParentClassPath(libraryPathList);
             */
            LibClassifier<AppLibrary> classifier = new LibClassifier<>(AppLibrary.class, launcher.getEnvironmentType(), this);
            var cpl = new ArrayList<>(launcher.getClassPath());
            var cplD = new ArrayList<Path>();
            for (Path path : cpl) {
                if (!Files.isDirectory(path)){
                    if (!path.toFile().getName().endsWith(".jar")) {
                        cplD.add(path);
                    }
                }
            }
            cpl.removeAll(cplD);
            classifier.process(cpl);
            var exMods = arguments.getOrDefault("library-path", null);
            if (exMods != null) {
                String[] s = exMods.split(";");
                for (String string : s) {
                    classifier.process(Path.of(string));
                }
            }

            var log4jAvailable = classifier.has(AppLibrary.LOG4J_API) && classifier.has(AppLibrary.LOG4J_CORE);
            var slf4jAvailable = classifier.has(AppLibrary.SLF4J_API) && classifier.has(AppLibrary.SLF4J_CORE);
            boolean hasLogLib = log4jAvailable || slf4jAvailable;

            Log.configureBuiltin(hasLogLib, !hasLogLib);

            launcher.setValidParentClassPath(classifier.getSystemLibraries());
            List<Path> unmatchedOrigins = classifier.getUnmatchedOrigins();
            for (Path unmatchedOrigin : unmatchedOrigins) {
                launcher.addToClassPath(unmatchedOrigin);
            }

            // 被 AppLibrary 认出来的日志库(gson/log4j/slf4j)不会进 unmatchedOrigins, 这里不补一手
            // 就谁都不加, game 侧(hnnapp 的 Utils)加载时抛 "hasn't been exposed to the game"。
            // 分支与 fabric 官方 MinecraftGameProvider 的 logJars / miscGameLibraries 对齐:
            //   hasLogLib    -> logJars,            game 侧靠这套日志实现
            //   !hasLogLib   -> miscLogLibs,        只认出来半套(缺 api 或 core)时也别丢, 照样塞进去
            var logJars = new ArrayList<Path>();
            var miscLogLibs = new ArrayList<Path>();
            for (AppLibrary lib : AppLibrary.LOGGING) {
                Path origin = classifier.getOrigin(lib);
                if (origin == null) continue;
                if (hasLogLib) {
                    if (!logJars.contains(origin)) logJars.add(origin);
                } else if (!origin.equals(app_jar) && !miscLogLibs.contains(origin)) {
                    // 官方这里是 !gameJars.contains(path): 已经是游戏本体的 jar 不重复加。
                    // neoloader 只有一个 game jar, 对应 app_jar。
                    miscLogLibs.add(origin);
                }
            }
            for (Path jar : logJars) {
                launcher.addToClassPath(jar);
                Log.debug(LogCategory.GAME_PROVIDER, "logger lib to game classpath: " + jar);
            }
            for (Path jar : miscLogLibs) {
                launcher.addToClassPath(jar);
                Log.debug(LogCategory.GAME_PROVIDER, "misc logger lib to game classpath: " + jar);
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        //launcher.setValidParentClassPath(result);
        Log.info(LogCategory.GAME_PROVIDER, "Unlocking app!");
        launcher.addToClassPath(app_jar);

        Log.info(LogCategory.GAME_PROVIDER, "Unlocking legacy mods!");
        String cp = System.getProperty("user.dir");
        File path = new File(cp, "mods");
        if (!path.exists()) path.mkdirs();
        // 创建 Path 对象
        Path folder = Paths.get(path.toURI());
        List<Path> list = new ArrayList<>();
        // 使用 Files.walk 方法递归获取文件夹内的所有文件
        try {
            Files.walk(folder)
                    .filter(Files::isRegularFile)
                    .forEach(filePath -> {
                        File file = filePath.toFile();
                        if (file.getName().toLowerCase().endsWith(".jar")) {
                            list.add(file.toPath());
                        }
                    });
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        for (Path path1 : list) {
            launcher.addToClassPath(path1);
        }
        Log.info(LogCategory.GAME_PROVIDER, "Unlocking extra mods!");
        var exMods = arguments.getOrDefault("extra-mods", null);
        if (exMods != null) {
            String[] s = exMods.split(" ");
            for (String string : s) {
                launcher.addToClassPath(Path.of(string));
            }
        }
        //MixinExtrasBootstrap.init();
    }

    @Override
    public void launch(ClassLoader loader) {
        String targetClass = getEntrypoint();

        try {
            Class<?> c = loader.loadClass(targetClass);
            Method m = c.getMethod("main", String[].class, URL[].class);
            m.invoke(null, getArguments().toArray(), ((URLClassLoader) loader).getURLs());
        }
        catch(InvocationTargetException e) {
            throw new FormattedException("The app has crashed!", e.getCause());
        }
        catch(ReflectiveOperationException e) {
            throw new FormattedException("Failed to start the app", e);
        }
    }

    @Override
    public Arguments getArguments() {
        return arguments;
    }

    @Override
    public String[] getLaunchArguments(boolean sanitize) {
        return arguments.toArray();
    }

    @Override
    public boolean hasAwtSupport() {
        return GameProvider.super.hasAwtSupport();
    }
}
