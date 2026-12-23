package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

final class CreativeTabPaging21 implements MarrowBridge.CreativePagingHook21 {
    private static final String ITEM = "net/minecraft/world/item/";
    private static final String TAB = ITEM + "CreativeModeTab";
    private static final String TABS = ITEM + "CreativeModeTabs";
    private static final String SCREEN = "net/minecraft/client/gui/screens/Screen";
    private static final String CONTAINER = "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen";
    private static final String CREATIVE = "net/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen";
    private static final String WIDGET = "net/minecraft/client/gui/components/AbstractWidget";
    private static final String BUTTON = "net/minecraft/client/gui/components/Button";
    private static final String BUILDER = BUTTON + "$Builder";
    private static final String ON_PRESS = BUTTON + "$OnPress";
    private static final String LISTENER = "net/minecraft/client/gui/components/events/GuiEventListener";
    private static final String COMPONENT = "net/minecraft/network/chat/Component";
    private static final int COLUMNS = 5;
    private static final int PAGE_SIZE = COLUMNS * 2;

    private final CreativeTabRegistration21 registration;
    private final HostDiagRing diag;
    private final MethodHandle nativeTabs, column, row, getType, selected, select, defaultTab;
    private final MethodHandle cachedParameters;
    private final MethodHandle literal, buttonBuilder, bounds, build, addWidget, left, top, width;
    private final MethodHandle widgetVisible, widgetActive;
    private final Object topRow, bottomRow;
    private final Class<?> pressType;
    private WeakReference<Object> screenRef = new WeakReference<Object>(null);
    private Object previousButton, nextButton, selectedBeforeRefresh;
    private List<?> lastVisible;
    private Object lastParameters;
    private List<Object> base = Collections.emptyList();
    private List<Object> fixed = Collections.emptyList();
    private List<Object> modTabs = Collections.emptyList();
    private List<?> current;
    private final Map<Object, Integer> positions = new IdentityHashMap<Object, Integer>();
    private int page;

    static void installVanillaFallback(SymbolTable syms, ClassLoader loader) throws ReflectiveOperationException {
        MethodHandle tabs = method(syms, loader, TABS, "tabs", "()Ljava/util/List;", true);
        MethodHandle col = method(syms, loader, TAB, "getColumn", "()I", false);
        MethodHandle row = method(syms, loader, TAB, "getRow", "()L" + TAB + "$Row;", false);
        MarrowBridge.installCreativePagingFallback21(tabs, col, row);
    }

    static CreativeTabPaging21 prepare(CreativeTabRegistration21 registration, SymbolTable syms,
                                       ClassLoader loader, HostDiagRing diag) throws ReflectiveOperationException {
        Class<?> screen = mappedClass(syms, loader, CREATIVE);
        if (!screen.getDeclaredField(Mc21PatchPlan.CREATIVE_PAGING_MARKER_FIELD).isSynthetic()) {
            throw new IllegalStateException("Creative screen paging transform incomplete");
        }
        return new CreativeTabPaging21(registration, syms, loader, diag);
    }

    private CreativeTabPaging21(CreativeTabRegistration21 registration, SymbolTable syms, ClassLoader loader,
                                HostDiagRing diag)
            throws ReflectiveOperationException {
        this.registration = registration;
        this.diag = diag;
        nativeTabs = method(syms, loader, TABS, "tabs", "()Ljava/util/List;", true);
        cachedParameters = field(syms, loader, TABS, "CACHED_PARAMETERS", false);
        column = method(syms, loader, TAB, "getColumn", "()I", false);
        row = method(syms, loader, TAB, "getRow", "()L" + TAB + "$Row;", false);
        getType = method(syms, loader, TAB, "getType", "()L" + TAB + "$Type;", false);
        selected = field(syms, loader, CREATIVE, "selectedTab", false);
        select = method(syms, loader, CREATIVE, "selectTab", "(L" + TAB + ";)V", false);
        defaultTab = method(syms, loader, TABS, "getDefaultTab", "()L" + TAB + ";", true);
        topRow = staticField(syms, loader, TAB + "$Row", "TOP");
        bottomRow = staticField(syms, loader, TAB + "$Row", "BOTTOM");
        left = field(syms, loader, CONTAINER, "leftPos", false);
        top = field(syms, loader, CONTAINER, "topPos", false);
        width = field(syms, loader, CONTAINER, "imageWidth", false);
        widgetVisible = field(syms, loader, WIDGET, "visible", true);
        widgetActive = field(syms, loader, WIDGET, "active", true);
        pressType = mappedClass(syms, loader, ON_PRESS);
        literal = method(syms, loader, COMPONENT, "literal", "(Ljava/lang/String;)L"
            + "net/minecraft/network/chat/MutableComponent;", true);
        buttonBuilder = method(syms, loader, BUTTON, "builder", "(L" + COMPONENT + ";L" + ON_PRESS
            + ";)L" + BUILDER + ";", true);
        bounds = method(syms, loader, BUILDER, "bounds", "(IIII)L" + BUILDER + ";", false);
        build = method(syms, loader, BUILDER, "build", "()L" + BUTTON + ";", false);
        addWidget = method(syms, loader, SCREEN, "addRenderableWidget", "(L" + LISTENER + ";)L" + LISTENER + ";", false);
    }

    @Override public List<?> onCreativeVisibleTabs() {
        if (current != null) {
            return current;
        }
        try {
            List<?> visible = (List<?>) nativeTabs.invoke();
            List<Object> initial = new ArrayList<Object>(visible);
            initial.removeAll(registration.tabs());
            return initial;
        } catch (Throwable t) {
            throw linkage(t);
        }
    }

    @Override public int onCreativeTabColumn(Object tab) {
        Integer slot = positions.get(tab);
        if (slot != null) {
            return slot.intValue() % COLUMNS;
        }
        try {
            return registration.tabs().contains(tab) ? 0 : (int) column.invoke(tab);
        } catch (Throwable t) {
            throw linkage(t);
        }
    }

    @Override public Object onCreativeTabRow(Object tab) {
        Integer slot = positions.get(tab);
        if (slot != null) {
            return slot.intValue() < COLUMNS ? topRow : bottomRow;
        }
        try {
            return row.invoke(tab);
        } catch (Throwable t) {
            throw linkage(t);
        }
    }

    @Override public void onCreativeScreenInit(Object screen) {
        if (registration.tabs().isEmpty()) {
            return;
        }
        try {
            screenRef = new WeakReference<Object>(screen);
            lastVisible = null;
            lastParameters = null;
            previousButton = nextButton = null;
            update(screen, null);
            int x = (int) left.invoke(screen);
            int y = (int) top.invoke(screen) - 51;
            int w = (int) width.invoke(screen);
            previousButton = addButton(screen, "<", x, y, -1);
            nextButton = addButton(screen, ">", x + w - 20, y, 1);
            updateButtons();
        } catch (Throwable t) {
            throw linkage(t);
        }
    }

    @Override public void onCreativeTabsRefreshing(Object screen) {
        if (screenRef.get() == screen) {
            try {
                selectedBeforeRefresh = selected.invoke();
            } catch (Throwable t) {
                throw linkage(t);
            }
        }
    }

    @Override public void onCreativeTabsRefreshed(Object screen) {
        if (screenRef.get() != screen) {
            return;
        }
        try {
            if (lastVisible == null || cachedParameters.invoke() != lastParameters) {
                update(screen, selectedBeforeRefresh);
            }
        } catch (Throwable t) {
            throw linkage(t);
        }
    }

    private void update(Object screen, Object previousSelection) throws Throwable {
        lastParameters = cachedParameters.invoke();
        List<?> visible = (List<?>) nativeTabs.invoke();
        Object selection = selected.invoke();
        if (!visible.equals(lastVisible)) {
            lastVisible = visible;
            base = new ArrayList<Object>();
            fixed = new ArrayList<Object>();
            modTabs = new ArrayList<Object>();
            List<Object> registered = registration.tabs();
            for (Object tab : visible) {
                if (!registered.contains(tab)) {
                    base.add(tab);
                    if (((Enum<?>) getType.invoke(tab)).ordinal() != 0 || (int) column.invoke(tab) >= COLUMNS) {
                        fixed.add(tab);
                    }
                }
            }
            for (Object tab : registered) {
                if (visible.contains(tab)) {
                    modTabs.add(tab);
                }
            }
            int last = lastPage();
            if (previousSelection != null && previousSelection != selection && !visible.contains(previousSelection)
                    && selection == defaultTab.invoke() && page > 0 && last > 0) {
                selection = modTabs.get((Math.min(page, last) - 1) * PAGE_SIZE);
                select.invoke(screen, selection);
            }
            int selectionPage = pageOf(selection);
            page = selectionPage < 0 ? Math.min(page, last) : selectionPage;
            publishPage();
        }
        selectedBeforeRefresh = selection;
    }

    private Object addButton(Object screen, String text, int x, int y, final int delta) throws Throwable {
        Object action = Proxy.newProxyInstance(pressType.getClassLoader(), new Class<?>[] { pressType },
            (p, m, args) -> {
                if (m.getDeclaringClass() == Object.class) {
                    if ("hashCode".equals(m.getName())) return System.identityHashCode(p);
                    if ("equals".equals(m.getName())) return p == args[0];
                    return "Marrow creative page control";
                }
                changePage(delta);
                return null;
            });
        Object builder = buttonBuilder.invoke(literal.invoke(text), action);
        Object button = build.invoke(bounds.invoke(builder, x, y, 20, 20));
        addWidget.invoke(screen, button);
        return button;
    }

    private void changePage(int delta) {
        int target = page + delta;
        Object screen = screenRef.get();
        if (screen == null || target < 0 || target > lastPage()) {
            return;
        }
        try {
            Object selection = selected.invoke();
            if (!fixed.contains(selection)) {
                selection = target == 0 ? defaultTab.invoke() : modTabs.get((target - 1) * PAGE_SIZE);
                select.invoke(screen, selection);
            }
            selectedBeforeRefresh = selection;
            page = target;
            publishPage();
        } catch (Throwable t) {
            if (t instanceof Error) throw (Error) t;
            diag.warn("MC21_CREATIVE_PAGE", String.valueOf(t));
        }
    }

    private int pageOf(Object tab) {
        int i = modTabs.indexOf(tab);
        return i >= 0 ? i / PAGE_SIZE + 1 : fixed.contains(tab) ? -1 : 0;
    }

    private int lastPage() {
        return (modTabs.size() + PAGE_SIZE - 1) / PAGE_SIZE;
    }

    private void publishPage() throws Throwable {
        positions.clear();
        if (page == 0) {
            current = base;
        } else {
            List<Object> paged = new ArrayList<Object>(fixed);
            int first = (page - 1) * PAGE_SIZE;
            for (int i = first; i < Math.min(first + PAGE_SIZE, modTabs.size()); i++) {
                Object tab = modTabs.get(i);
                positions.put(tab, Integer.valueOf(i - first));
                paged.add(tab);
            }
            current = paged;
        }
        updateButtons();
    }

    private void updateButtons() throws Throwable {
        if (previousButton != null && nextButton != null) {
            int last = lastPage();
            widgetVisible.invoke(previousButton, last > 0);
            widgetVisible.invoke(nextButton, last > 0);
            widgetActive.invoke(previousButton, page > 0);
            widgetActive.invoke(nextButton, page < last);
        }
    }

    private static RuntimeException linkage(Throwable t) {
        if (t instanceof Error) throw (Error) t;
        return new IllegalStateException("Creative paging", t);
    }

    private static Class<?> mappedClass(SymbolTable syms, ClassLoader loader, String owner) throws ClassNotFoundException {
        String name = syms.findClass(owner);
        if (name == null) throw new IllegalStateException("Missing mapping for " + owner);
        return Class.forName(name.replace('/', '.'), false, loader);
    }

    private static MethodHandle method(SymbolTable syms, ClassLoader loader, String owner, String name,
                                       String desc, boolean isStatic) throws ReflectiveOperationException {
        SymbolTable.Entry entry = syms.findMethod(owner, name, desc);
        if (entry == null) throw new IllegalStateException("Missing mapping for " + owner + "." + name + desc);
        Class<?> cls = mappedClass(syms, loader, owner);
        MethodType type = MethodType.fromMethodDescriptorString(entry.desc(), loader);
        Method m = cls.getDeclaredMethod(entry.name(), type.parameterArray());
        if (java.lang.reflect.Modifier.isStatic(m.getModifiers()) != isStatic || m.getReturnType() != type.returnType()) {
            throw new NoSuchMethodException(owner + "." + name + desc);
        }
        m.setAccessible(true);
        return MethodHandles.lookup().unreflect(m);
    }

    private static MethodHandle field(SymbolTable syms, ClassLoader loader, String owner, String name,
                                      boolean setter) throws ReflectiveOperationException {
        SymbolTable.Entry entry = syms.findField(owner, name);
        if (entry == null) throw new IllegalStateException("Missing mapping for " + owner + "." + name);
        Field f = mappedClass(syms, loader, owner).getDeclaredField(entry.name());
        f.setAccessible(true);
        return setter ? MethodHandles.lookup().unreflectSetter(f) : MethodHandles.lookup().unreflectGetter(f);
    }

    private static Object staticField(SymbolTable syms, ClassLoader loader, String owner, String name)
            throws ReflectiveOperationException {
        SymbolTable.Entry entry = syms.findField(owner, name);
        if (entry == null) throw new IllegalStateException("Missing mapping for " + owner + "." + name);
        Field f = mappedClass(syms, loader, owner).getDeclaredField(entry.name());
        return f.get(null);
    }
}
