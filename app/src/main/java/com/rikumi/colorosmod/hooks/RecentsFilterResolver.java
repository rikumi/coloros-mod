package com.rikumi.colorosmod.hooks;

import android.app.TaskInfo;
import com.rikumi.colorosmod.xposed.XC_LoadPackage;
import com.rikumi.colorosmod.xposed.XposedHelpers;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Resolves {@code OplusRecentTasksFilter#filterTaskInfo} and extracts {@link TaskInfo} entries
 * from {@code GroupedTaskInfo} / {@code GroupedRecentTaskInfo} across ColorOS 15–17 releases
 * without depending on single-release R8 names.
 */
final class RecentsFilterResolver {
    private static final String FILTER_TAG = "OplusRecentTasksFilter";
    private static final String FILTER_HIDDEN_PREFIX = "filter(), hidden: ";
    private static final String[] KNOWN_FILTER_CLASSES = {
            "com.oplus.quickstep.data.OplusRecentTasksFilter",
            "lo7", // Launcher 17.6.3
            "tm7", // Launcher 17 F21
            "ko.a", // Launcher 17.3.12
    };

    private static final Map<ClassLoader, ResolvedFilter> FILTER_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<ClassLoader, String> HINTED_FILTER_CLASSES =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Class<?>, GroupAccess> GROUP_ACCESS_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    static void rememberFilterClass(ClassLoader cl, String className) {
        if (cl != null && className != null && !className.isEmpty()) {
            HINTED_FILTER_CLASSES.put(cl, className);
        }
    }

    static final class ResolvedFilter {
        final Class<?> groupedClass;
        final Class<?> filterClass;
        final List<Method> filterMethods;

        ResolvedFilter(Class<?> groupedClass, Class<?> filterClass, List<Method> filterMethods) {
            this.groupedClass = groupedClass;
            this.filterClass = filterClass;
            this.filterMethods = filterMethods;
        }
    }

    static ResolvedFilter resolve(XC_LoadPackage.LoadPackageParam lp) {
        if (lp == null || lp.classLoader == null) return null;
        ResolvedFilter cached = FILTER_CACHE.get(lp.classLoader);
        if (cached != null) return cached;

        Class<?> grouped = XposedHelpers.findClassIfExists(
                "com.android.wm.shell.shared.GroupedTaskInfo", lp.classLoader);
        if (grouped == null) {
            grouped = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.util.GroupedRecentTaskInfo", lp.classLoader);
        }
        if (grouped == null) return null;

        ResolvedFilter resolved = tryKnownCandidates(lp.classLoader, grouped);
        if (resolved == null) {
            String apkPath = lp.appInfo != null ? lp.appInfo.sourceDir : null;
            if (apkPath != null) {
                String discovered = findFilterClassInApk(apkPath, grouped.getName());
                if (discovered != null) {
                    resolved = tryClass(lp.classLoader, discovered, grouped);
                }
            }
        }
        if (resolved != null) {
            FILTER_CACHE.put(lp.classLoader, resolved);
        }
        return resolved;
    }

    private static ResolvedFilter tryKnownCandidates(ClassLoader cl, Class<?> grouped) {
        String shared = HINTED_FILTER_CLASSES.get(cl);
        if (shared != null) {
            ResolvedFilter hit = tryClass(cl, shared, grouped);
            if (hit != null) return hit;
        }
        for (String name : KNOWN_FILTER_CLASSES) {
            if (name.equals(shared)) continue;
            ResolvedFilter hit = tryClass(cl, name, grouped);
            if (hit != null) return hit;
        }
        return null;
    }

    private static ResolvedFilter tryClass(ClassLoader cl, String className, Class<?> grouped) {
        Class<?> cls = XposedHelpers.findClassIfExists(className, cl);
        if (cls == null) return null;
        List<Method> methods = findFilterMethods(cls, grouped);
        if (methods.isEmpty()) return null;
        return new ResolvedFilter(grouped, cls, methods);
    }

    static List<Method> findFilterMethods(Class<?> filterClass, Class<?> grouped) {
        List<Method> exactArrayList = new ArrayList<>();
        List<Method> listFallback = new ArrayList<>();
        for (Method method : filterClass.getDeclaredMethods()) {
            if (method.getReturnType() != boolean.class) continue;
            Class<?>[] args = method.getParameterTypes();
            // filterTaskInfo / d / b: do not hook filterTask(GroupTask), whose
            // boolean result has a different role in the model pipeline.
            if (args.length != 4 || args[0] != int.class || args[1] != int.class || args[2] != grouped) {
                continue;
            }
            if (args[3] == ArrayList.class) {
                exactArrayList.add(method);
            } else if (args[3] == List.class) {
                listFallback.add(method);
            }
        }
        return exactArrayList.isEmpty() ? listFallback : exactArrayList;
    }

    /**
     * Extracts all distinct non-null {@link TaskInfo} instances represented by a
     * {@code GroupedTaskInfo} or {@code GroupedRecentTaskInfo}, preserving single vs.
     * multi-task (split/desk) cardinality regardless of R8 renaming.
     */
    static List<TaskInfo> extractTasks(Object group) {
        if (group == null) return Collections.emptyList();
        List<TaskInfo> out = new ArrayList<>(2);
        Set<Integer> seenTaskIds = new HashSet<>();
        extractTasksInto(group, out, seenTaskIds, 0);
        return out;
    }

    private static void extractTasksInto(Object group, List<TaskInfo> out,
            Set<Integer> seenTaskIds, int depth) {
        if (group == null || depth > 4) return;
        GroupAccess access = GROUP_ACCESS_CACHE.computeIfAbsent(group.getClass(), GroupAccess::new);
        int before = out.size();

        if (access.getTaskInfoList != null) {
            try {
                Object list = access.getTaskInfoList.invoke(group);
                collectFromValue(list, group.getClass(), out, seenTaskIds, depth);
                if (out.size() > before) return;
            } catch (Throwable ignored) { }
        }

        if (!access.namedGetters.isEmpty()) {
            for (Method getter : access.namedGetters) {
                try {
                    addTask(getter.invoke(group), out, seenTaskIds);
                } catch (Throwable ignored) { }
            }
            for (Field nestedField : access.nestedGroupFields) {
                try {
                    collectNested(nestedField.get(group), group.getClass(), out, seenTaskIds, depth);
                } catch (Throwable ignored) { }
            }
            if (out.size() > before) return;
        }

        for (Field field : access.taskFields) {
            try {
                collectFromValue(field.get(group), group.getClass(), out, seenTaskIds, depth);
            } catch (Throwable ignored) { }
        }
        if (out.size() > before) return;

        for (Method getter : access.zeroArgTaskGetters) {
            try {
                addTask(getter.invoke(group), out, seenTaskIds);
            } catch (Throwable ignored) { }
        }
    }

    private static void collectFromValue(Object value, Class<?> groupType, List<TaskInfo> out,
            Set<Integer> seenTaskIds, int depth) {
        if (value == null) return;
        if (value instanceof TaskInfo) {
            addTask(value, out, seenTaskIds);
        } else if (groupType.isInstance(value)) {
            extractTasksInto(value, out, seenTaskIds, depth + 1);
        } else if (value.getClass().isArray()) {
            int len = Array.getLength(value);
            for (int i = 0; i < len; i++) {
                Object elem = Array.get(value, i);
                if (elem instanceof TaskInfo) addTask(elem, out, seenTaskIds);
                else if (groupType.isInstance(elem)) extractTasksInto(elem, out, seenTaskIds, depth + 1);
            }
        } else if (value instanceof Iterable<?> iterable) {
            for (Object elem : iterable) {
                if (elem instanceof TaskInfo) addTask(elem, out, seenTaskIds);
                else if (groupType.isInstance(elem)) extractTasksInto(elem, out, seenTaskIds, depth + 1);
            }
        }
    }

    private static void collectNested(Object value, Class<?> groupType, List<TaskInfo> out,
            Set<Integer> seenTaskIds, int depth) {
        if (value == null) return;
        if (groupType.isInstance(value)) {
            extractTasksInto(value, out, seenTaskIds, depth + 1);
        } else if (value instanceof Iterable<?> iterable) {
            for (Object elem : iterable) {
                if (groupType.isInstance(elem)) extractTasksInto(elem, out, seenTaskIds, depth + 1);
            }
        }
    }

    private static void addTask(Object candidate, List<TaskInfo> out, Set<Integer> seenTaskIds) {
        if (!(candidate instanceof TaskInfo task)) return;
        for (TaskInfo existing : out) {
            if (existing == task) return;
        }
        int taskId = readPositiveTaskId(task);
        if (taskId > 0 && !seenTaskIds.add(taskId)) return;
        out.add(task);
    }

    private static volatile boolean sTaskIdFieldResolved;
    private static Field sTaskIdField;

    private static int readPositiveTaskId(TaskInfo task) {
        if (!sTaskIdFieldResolved) {
            try {
                Field f = TaskInfo.class.getField("taskId");
                f.setAccessible(true);
                sTaskIdField = f;
            } catch (Throwable ignored) {
                sTaskIdField = null;
            } finally {
                sTaskIdFieldResolved = true;
            }
        }
        Field f = sTaskIdField;
        if (f == null) return -1;
        try {
            int id = f.getInt(task);
            return id > 0 ? id : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static final class GroupAccess {
        final Method getTaskInfoList;
        final List<Method> namedGetters = new ArrayList<>();
        final List<Field> taskFields = new ArrayList<>();
        final List<Field> nestedGroupFields = new ArrayList<>();
        final List<Method> zeroArgTaskGetters = new ArrayList<>();

        GroupAccess(Class<?> type) {
            Method listMethod = null;
            for (Class<?> cur = type; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                if (listMethod == null) {
                    try {
                        Method m = cur.getDeclaredMethod("getTaskInfoList");
                        if (!Modifier.isStatic(m.getModifiers())
                                && Collection.class.isAssignableFrom(m.getReturnType())) {
                            m.setAccessible(true);
                            listMethod = m;
                        }
                    } catch (NoSuchMethodException ignored) { }
                }
                for (String name : new String[]{"getTaskInfo1", "getTaskInfo2", "getTaskInfo3"}) {
                    try {
                        Method m = cur.getDeclaredMethod(name);
                        if (!Modifier.isStatic(m.getModifiers())
                                && TaskInfo.class.isAssignableFrom(m.getReturnType())) {
                            m.setAccessible(true);
                            namedGetters.add(m);
                        }
                    } catch (NoSuchMethodException ignored) { }
                }
                for (Field field : cur.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers())) continue;
                    Class<?> ft = field.getType();
                    if (TaskInfo.class.isAssignableFrom(ft)
                            || (ft.isArray() && TaskInfo.class.isAssignableFrom(ft.getComponentType()))
                            || Iterable.class.isAssignableFrom(ft)
                            || type.isAssignableFrom(ft)) {
                        field.setAccessible(true);
                        taskFields.add(field);
                        if (Iterable.class.isAssignableFrom(ft) || type.isAssignableFrom(ft)) {
                            nestedGroupFields.add(field);
                        }
                    }
                }
                for (Method m : cur.getDeclaredMethods()) {
                    if (Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 0) continue;
                    if (TaskInfo.class.isAssignableFrom(m.getReturnType())) {
                        m.setAccessible(true);
                        zeroArgTaskGetters.add(m);
                    }
                }
            }
            this.getTaskInfoList = listMethod;
        }
    }

    static String findFilterClassInApk(String apkPath, String groupedClassName) {
        String groupedDesc = "L" + groupedClassName.replace('.', '/') + ";";
        Set<String> signatureMatches = new HashSet<>();
        try (ZipFile zip = new ZipFile(apkPath)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.startsWith("classes") || !name.endsWith(".dex")) continue;
                byte[] dex = readEntry(zip, entry);
                DexScanResult res = scanDexForFilter(dex, groupedDesc);
                if (res.taggedClass != null) return res.taggedClass;
                signatureMatches.addAll(res.signatureClasses);
            }
        } catch (Throwable ignored) { }
        return signatureMatches.size() == 1 ? signatureMatches.iterator().next() : null;
    }

    private static final class DexScanResult {
        String taggedClass;
        final List<String> signatureClasses = new ArrayList<>();
    }

    private static DexScanResult scanDexForFilter(byte[] data, String groupedDesc) {
        DexScanResult result = new DexScanResult();
        if (data.length < 112) return result;
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int strSize = buf.getInt(56);
        int strOff = buf.getInt(60);
        int typeOff = buf.getInt(68);
        int protoSize = buf.getInt(72);
        int protoOff = buf.getInt(76);
        int mthOff = buf.getInt(92);
        int clsSize = buf.getInt(96);
        int clsOff = buf.getInt(100);

        int filterTagIdx = -1;
        int hiddenPrefixIdx = -1;
        boolean hasGrouped = false;
        for (int i = 0; i < strSize; i++) {
            String s = readDexString(data, buf, strOff, i);
            if (FILTER_TAG.equals(s)) filterTagIdx = i;
            else if (FILTER_HIDDEN_PREFIX.equals(s)) hiddenPrefixIdx = i;
            else if (groupedDesc.equals(s)) hasGrouped = true;
        }
        if (!hasGrouped) return result;

        Set<Integer> matchingProtos = new HashSet<>();
        for (int p = 0; p < protoSize; p++) {
            if (isFilterProto(data, buf, strOff, typeOff, protoOff, p, groupedDesc)) {
                matchingProtos.add(p);
            }
        }
        if (matchingProtos.isEmpty()) return result;

        int[] posRef = new int[1];
        for (int i = 0; i < clsSize; i++) {
            int base = clsOff + i * 32;
            int classIdx = buf.getInt(base);
            int classDataOff = buf.getInt(base + 24);
            if (classDataOff == 0) continue;
            posRef[0] = classDataOff;
            int sf = readUleb(data, posRef);
            int if_ = readUleb(data, posRef);
            int dm = readUleb(data, posRef);
            int vm = readUleb(data, posRef);
            for (int f = 0; f < sf + if_; f++) {
                readUleb(data, posRef);
                readUleb(data, posRef);
            }
            boolean hasFilterSig = false;
            List<Integer> methodCodeOffsets = null;
            for (int listIdx = 0; listIdx < 2; listIdx++) {
                int count = listIdx == 0 ? dm : vm;
                int mid = 0;
                for (int m = 0; m < count; m++) {
                    mid += readUleb(data, posRef);
                    readUleb(data, posRef);
                    int codeOff = readUleb(data, posRef);
                    int protoIdx = buf.getShort(mthOff + mid * 8 + 2) & 0xffff;
                    if (matchingProtos.contains(protoIdx)) {
                        hasFilterSig = true;
                    }
                    if (codeOff != 0 && (filterTagIdx >= 0 || hiddenPrefixIdx >= 0)) {
                        if (methodCodeOffsets == null) methodCodeOffsets = new ArrayList<>();
                        methodCodeOffsets.add(codeOff);
                    }
                }
            }
            if (hasFilterSig) {
                String className = descriptorToClassName(readDexType(data, buf, strOff, typeOff, classIdx));
                if (methodCodeOffsets != null) {
                    for (int codeOff : methodCodeOffsets) {
                        if (methodReferencesString(data, buf, codeOff, filterTagIdx, hiddenPrefixIdx)) {
                            result.taggedClass = className;
                            return result;
                        }
                    }
                }
                if (!className.startsWith("android.") && !className.startsWith("java.")) {
                    result.signatureClasses.add(className);
                }
            }
        }
        return result;
    }

    private static boolean isFilterProto(byte[] data, ByteBuffer buf,
            int strOff, int typeOff, int protoOff, int protoIdx, String groupedDesc) {
        int pBase = protoOff + protoIdx * 12;
        int retTypeIdx = buf.getInt(pBase + 4);
        if (!"Z".equals(readDexType(data, buf, strOff, typeOff, retTypeIdx))) return false;
        int paramsOff = buf.getInt(pBase + 8);
        if (paramsOff == 0 || buf.getInt(paramsOff) != 4) return false;
        int p0 = buf.getShort(paramsOff + 4) & 0xffff;
        int p1 = buf.getShort(paramsOff + 6) & 0xffff;
        int p2 = buf.getShort(paramsOff + 8) & 0xffff;
        int p3 = buf.getShort(paramsOff + 10) & 0xffff;
        if (!"I".equals(readDexType(data, buf, strOff, typeOff, p0))
                || !"I".equals(readDexType(data, buf, strOff, typeOff, p1))
                || !groupedDesc.equals(readDexType(data, buf, strOff, typeOff, p2))) {
            return false;
        }
        String listDesc = readDexType(data, buf, strOff, typeOff, p3);
        return "Ljava/util/ArrayList;".equals(listDesc) || "Ljava/util/List;".equals(listDesc);
    }

    private static boolean methodReferencesString(byte[] data, ByteBuffer buf,
            int codeOff, int strIdx1, int strIdx2) {
        int insnsSize = buf.getInt(codeOff + 12);
        int insnsOff = codeOff + 16;
        int pos = 0;
        while (pos < insnsSize) {
            int u0 = buf.getShort(insnsOff + pos * 2) & 0xffff;
            int op = u0 & 0xff;
            if (u0 == 0x0100) {
                if (pos + 2 > insnsSize) break;
                int sz = buf.getShort(insnsOff + (pos + 1) * 2) & 0xffff;
                pos += sz * 2 + 4;
                continue;
            } else if (u0 == 0x0200) {
                if (pos + 2 > insnsSize) break;
                int sz = buf.getShort(insnsOff + (pos + 1) * 2) & 0xffff;
                pos += sz * 4 + 2;
                continue;
            } else if (u0 == 0x0300) {
                if (pos + 4 > insnsSize) break;
                int ew = buf.getShort(insnsOff + (pos + 1) * 2) & 0xffff;
                long sz = buf.getInt(insnsOff + (pos + 2) * 2) & 0xffffffffL;
                long advance = (sz * ew + 1L) / 2L + 4L;
                if (advance <= 0 || pos + advance > insnsSize) break;
                pos += (int) advance;
                continue;
            }
            if (op == 0x1a && pos + 1 < insnsSize) {
                int idx = buf.getShort(insnsOff + (pos + 1) * 2) & 0xffff;
                if ((strIdx1 >= 0 && idx == strIdx1) || (strIdx2 >= 0 && idx == strIdx2)) return true;
            } else if (op == 0x1b && pos + 2 < insnsSize) {
                int idx = buf.getInt(insnsOff + (pos + 1) * 2);
                if ((strIdx1 >= 0 && idx == strIdx1) || (strIdx2 >= 0 && idx == strIdx2)) return true;
            }
            pos += opcodeLength(op);
        }
        return false;
    }

    private static byte[] readEntry(ZipFile zip, ZipEntry entry) throws Exception {
        try (InputStream in = zip.getInputStream(entry)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.max(4096, entry.getSize()));
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static String readDexType(byte[] data, ByteBuffer buf, int strOff, int typeOff, int typeIdx) {
        return readDexString(data, buf, strOff, buf.getInt(typeOff + typeIdx * 4));
    }

    private static String readDexString(byte[] data, ByteBuffer buf, int strOff, int strIdx) {
        int off = buf.getInt(strOff + strIdx * 4);
        int[] p = new int[]{off};
        readUleb(data, p);
        int start = p[0];
        int end = start;
        while (end < data.length && data[end] != 0) end++;
        return new String(data, start, end - start, StandardCharsets.UTF_8);
    }

    private static int readUleb(byte[] data, int[] posRef) {
        int result = 0;
        int shift = 0;
        int p = posRef[0];
        while (true) {
            int b = data[p++] & 0xff;
            result |= (b & 0x7f) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
        }
        posRef[0] = p;
        return result;
    }

    private static String descriptorToClassName(String desc) {
        if (desc.startsWith("L") && desc.endsWith(";")) {
            return desc.substring(1, desc.length() - 1).replace('/', '.');
        }
        return desc;
    }

    private static int opcodeLength(int op) {
        if (op == 0x18) return 5;
        if (op == 0xfa || op == 0xfb) return 4;
        if ((op >= 0x6e && op <= 0x72) || (op >= 0x74 && op <= 0x78)
                || op == 0xfc || op == 0xfd
                || op == 0x03 || op == 0x06 || op == 0x09 || op == 0x14 || op == 0x17
                || op == 0x1b || op == 0x24 || op == 0x25 || op == 0x26
                || op == 0x2a || op == 0x2b || op == 0x2c) return 3;
        if ((op >= 0x44 && op <= 0x6d) || (op >= 0x90 && op <= 0xaf)
                || (op >= 0xd0 && op <= 0xe2) || (op >= 0x2d && op <= 0x3d)
                || op == 0x02 || op == 0x05 || op == 0x08 || op == 0x13 || op == 0x15
                || op == 0x16 || op == 0x19 || op == 0x1a || op == 0x1c || op == 0x1f
                || op == 0x20 || op == 0x22 || op == 0x23 || op == 0x29
                || op == 0xfe || op == 0xff) return 2;
        return 1;
    }

    private RecentsFilterResolver() {}
}
