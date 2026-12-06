# mini-spring Bean 生命周期全流程解析

> 入口：[`AbstractApplicationContext#refresh()`](../src/main/java/org/springframework/context/support/AbstractApplicationContext.java#L35-L60)
>
> 范围：以 `refresh()` 为起点，串联 BeanFactory 创建、BeanDefinition 加载、容器扩展点、Bean 实例化与初始化、AOP 代理织入、循环依赖处理、事件发布与容器关闭。
>
> 说明：本文所有结论均来自当前工作区源码；行号可能与后续改动不一致，以方法名为准。

---

## 0. 先把全局地图画出来

mini-spring 的启动过程可以概括为一句话：

**加载 BeanDefinition → 准备容器级组件（BFPP/BPP/事件器）→ 提前实例化单例 → 每个 Bean 走完整生命周期（含 AOP 代理）→ 发布刷新完成事件。**

从 `refresh()` 往下看，真正的“Bean 生命周期”发生在第 7 步 `finishBeanFactoryInitialization()` 触发的 `preInstantiateSingletons()` 中；而 AOP 并不是一条独立支线，它是通过 `BeanPostProcessor` 嵌入到 Bean 初始化的最后一步。

```
refresh()
 ├─ 1. refreshBeanFactory()                     创建 BeanFactory + 加载 BeanDefinition
 ├─ 2. addBeanPostProcessor(ApplicationContextAwareProcessor)
 ├─ 3. invokeBeanFactoryPostProcessors()        修改 BeanDefinition（占位符替换等）
 ├─ 4. registerBeanPostProcessors()             注册 Bean 级扩展点
 ├─ 5. initApplicationEventMulticaster()        初始化事件广播器
 ├─ 6. registerListeners()                      注册事件监听器
 ├─ 7. finishBeanFactoryInitialization()
 │    ├─ 设置 ConversionService
 │    └─ preInstantiateSingletons()             ★ 单例 Bean 生命周期在这里展开
 └─ 8. finishRefresh()                          发布 ContextRefreshedEvent
```

```mermaid
flowchart TD
    R["refresh()"] --> S1["1. refreshBeanFactory()"]
    S1 --> S1a["createBeanFactory()<br/>DefaultListableBeanFactory"]
    S1a --> S1b["loadBeanDefinitions()<br/>XML 解析 + 包扫描"]
    S1b --> S1c["registerBeanDefinition()<br/>写入 beanDefinitionMap"]
    S1c --> S2["2. 添加 ApplicationContextAwareProcessor"]
    S2 --> S3["3. invokeBeanFactoryPostProcessors()<br/>修改 BeanDefinition"]
    S3 --> S4["4. registerBeanPostProcessors()<br/>注册 BPP"]
    S4 --> S5["5. initApplicationEventMulticaster()"]
    S5 --> S6["6. registerListeners()"]
    S6 --> S7["7. finishBeanFactoryInitialization()"]
    S7 --> S7a["setConversionService()"]
    S7a --> S7b["preInstantiateSingletons()<br/>单例 Bean 生命周期"]
    S7b --> S8["8. finishRefresh()<br/>发布 ContextRefreshedEvent"]
```

---

## 1. refresh() 总流程

[`AbstractApplicationContext#refresh()`](../src/main/java/org/springframework/context/support/AbstractApplicationContext.java#L35-L60) 只有 20 多行，但它是整个容器的“总装配线”：

```java
public void refresh() throws BeansException {
    //创建BeanFactory，并加载BeanDefinition
    refreshBeanFactory();
    ConfigurableListableBeanFactory beanFactory = getBeanFactory();

    //添加ApplicationContextAwareProcessor，让继承自ApplicationContextAware的bean能感知bean
    beanFactory.addBeanPostProcessor(new ApplicationContextAwareProcessor(this));

    //在bean实例化之前，执行BeanFactoryPostProcessor
    invokeBeanFactoryPostProcessors(beanFactory);

    //BeanPostProcessor需要提前与其他bean实例化之前注册
    registerBeanPostProcessors(beanFactory);

    //初始化事件发布者
    initApplicationEventMulticaster();

    //注册事件监听器
    registerListeners();

    //注册类型转换器和提前实例化单例bean
    finishBeanFactoryInitialization(beanFactory);

    //发布容器刷新完成事件
    finishRefresh();
}
```

| 步骤 | 方法 | 作用 | 关键产物 |
| --- | --- | --- | --- |
| 1 | `refreshBeanFactory()` | 创建 `DefaultListableBeanFactory`，读取 XML/扫描注解，注册 BeanDefinition | `beanDefinitionMap` |
| 2 | `addBeanPostProcessor(new ApplicationContextAwareProcessor(this))` | 让 Bean 能拿到 `ApplicationContext` | 第一个 BPP |
| 3 | `invokeBeanFactoryPostProcessors()` | 在所有 Bean 实例化前修改 BeanDefinition | `PropertyPlaceholderConfigurer` 等 |
| 4 | `registerBeanPostProcessors()` | 把 BPP 类型的 Bean 实例化并登记到工厂 | `AutowiredAnnotationBeanPostProcessor`、`DefaultAdvisorAutoProxyCreator` |
| 5 | `initApplicationEventMulticaster()` | 创建事件广播器并注册为单例 | `SimpleApplicationEventMulticaster` |
| 6 | `registerListeners()` | 实例化所有 `ApplicationListener` 并注册 | 监听器集合 |
| 7 | `finishBeanFactoryInitialization()` | 设置类型转换器，提前实例化所有非懒加载单例 | 所有单例 Bean |
| 8 | `finishRefresh()` | 发布容器刷新完成事件 | `ContextRefreshedEvent` |

这里有一个很重要的设计：**步骤 3、4、6 本身就是通过 `getBean()` 去“实例化”扩展点 Bean 的**，所以扩展点 Bean 也会走完整的 Bean 生命周期，只是它们触发的时机早于普通业务 Bean。

---

## 2. 阶段一：BeanFactory 创建与 BeanDefinition 加载

### 2.1 调用链

`refreshBeanFactory()` 是抽象方法，实现位于
[`AbstractRefreshableApplicationContext#refreshBeanFactory()`](../src/main/java/org/springframework/context/support/AbstractRefreshableApplicationContext.java#L19-L23)：

```java
protected final void refreshBeanFactory() throws BeansException {
    DefaultListableBeanFactory beanFactory = createBeanFactory();
    loadBeanDefinitions(beanFactory);
    this.beanFactory = beanFactory;
}
```

`loadBeanDefinitions()` 的实现位于
[`AbstractXmlApplicationContext#loadBeanDefinitions()`](../src/main/java/org/springframework/context/support/AbstractXmlApplicationContext.java#L12-L18)：

```java
protected void loadBeanDefinitions(DefaultListableBeanFactory beanFactory) {
    XmlBeanDefinitionReader beanDefinitionReader = new XmlBeanDefinitionReader(beanFactory, this);
    String[] configLocations = getConfigLocations();
    if (configLocations != null) {
        beanDefinitionReader.loadBeanDefinitions(configLocations);
    }
}
```

`ClassPathXmlApplicationContext` 在构造器中直接调用 `refresh()`，因此“new 容器”就等于“启动容器”：

```java
public ClassPathXmlApplicationContext(String[] configLocations) throws BeansException {
    this.configLocations = configLocations;
    refresh();
}
```

### 2.2 XML 解析：从标签到 BeanDefinition

[`XmlBeanDefinitionReader#doLoadBeanDefinitions()`](../src/main/java/org/springframework/beans/factory/xml/XmlBeanDefinitionReader.java#L75-L145) 做三件事：

1. 用 dom4j 读取 XML；
2. 处理 `<context:component-scan base-package="...">`，委托 `ClassPathBeanDefinitionScanner` 扫描注解类；
3. 遍历 `<bean>` 标签，组装 `BeanDefinition` 并注册。

`<bean>` 支持的能力：

| 属性/子标签 | 对应字段 | 说明 |
| --- | --- | --- |
| `id` / `name` | beanName | `id` 优先；都为空时用类名首字母小写 |
| `class` | `beanClass` | `Class.forName` 加载 |
| `init-method` | `initMethodName` | 初始化方法名 |
| `destroy-method` | `destroyMethodName` | 销毁方法名 |
| `scope` | `scope` / `singleton` / `prototype` | 默认 singleton |
| `lazyInit` | `lazyInit` | 默认 false |
| `<property name value>` | `PropertyValue` | 字面量值 |
| `<property name ref>` | `BeanReference` | 依赖另一个 Bean，延迟到填充属性时解析 |

```java
Object value = propertyValueAttribute;
if (StrUtil.isNotEmpty(propertyRefAttribute)) {
    value = new BeanReference(propertyRefAttribute);
}
PropertyValue propertyValue = new PropertyValue(propertyNameAttribute, value);
beanDefinition.getPropertyValues().addPropertyValue(propertyValue);
```

注意 `ref` 不会在这里解析成对象，而是先记成 `BeanReference`，等到 `applyPropertyValues()` 阶段再递归 `getBean()`。这正是“依赖注入”与“加载元数据”解耦的关键。

### 2.3 注解扫描：component-scan

[`ClassPathBeanDefinitionScanner#doScan()`](../src/main/java/org/springframework/context/annotation/ClassPathBeanDefinitionScanner.java#L25-L43)：

```java
public void doScan(String... basePackages) {
    for (String basePackage : basePackages) {
        Set<BeanDefinition> candidates = findCandidateComponents(basePackage);
        for (BeanDefinition candidate : candidates) {
            String beanScope = resolveBeanScope(candidate);   // 解析 @Scope
            if (StrUtil.isNotEmpty(beanScope)) {
                candidate.setScope(beanScope);
            }
            String beanName = determineBeanName(candidate);    // @Component.value 或类名首字母小写
            registry.registerBeanDefinition(beanName, candidate);
        }
    }

    //注册处理@Autowired和@Value注解的BeanPostProcessor
    registry.registerBeanDefinition(AUTOWIRED_ANNOTATION_PROCESSOR_BEAN_NAME,
            new BeanDefinition(AutowiredAnnotationBeanPostProcessor.class));
}
```

两个细节：

- 扫描只识别 `@Component`（通过 Hutool `ClassUtil.scanPackageByAnnotation`），`@Scope` 用于覆盖作用域。
- **`AutowiredAnnotationBeanPostProcessor` 不是硬编码进 `refresh()` 的，而是包扫描时顺带注册的**。如果不使用 `component-scan`，`@Autowired`/`@Value` 不会生效。

### 2.4 BeanDefinition：一切元数据的载体

[`BeanDefinition`](../src/main/java/org/springframework/beans/factory/config/BeanDefinition.java) 字段很少，但覆盖了生命周期所需信息：

| 字段 | 用途 |
| --- | --- |
| `beanClass` | 实例化依据 |
| `propertyValues` | 属性注入元数据（含 `BeanReference`） |
| `initMethodName` / `destroyMethodName` | 生命周期回调 |
| `scope` / `singleton` / `prototype` | 作用域 |
| `lazyInit` | 是否延迟实例化 |

`DefaultListableBeanFactory` 用一个 `Map<String, BeanDefinition>` 保存全部定义，并提供 `registerBeanDefinition` / `getBeanDefinition` / `containsBeanDefinition` / `getBeanDefinitionNames`。

---

## 3. 阶段二：ApplicationContextAwareProcessor

```java
beanFactory.addBeanPostProcessor(new ApplicationContextAwareProcessor(this));
```

[`ApplicationContextAwareProcessor`](../src/main/java/org/springframework/context/support/ApplicationContextAwareProcessor.java#L21-L26) 是一个极简 `BeanPostProcessor`，在 `postProcessBeforeInitialization` 中判断：

```java
if (bean instanceof ApplicationContextAware) {
    ((ApplicationContextAware) bean).setApplicationContext(applicationContext);
}
```

**为什么它必须第一个注册？**
因为它要保证后面被实例化的 BFPP、BPP、监听器以及普通 Bean，只要实现了 `ApplicationContextAware`，都能在初始化前拿到容器引用。注册位置就在 `refresh()` 的第 2 步，早于所有 `getBeansOfType` 调用。

---

## 4. 阶段三：BeanFactoryPostProcessor

[`invokeBeanFactoryPostProcessors()`](../src/main/java/org/springframework/context/support/AbstractApplicationContext.java#L87-L92)：

```java
Map<String, BeanFactoryPostProcessor> beanFactoryPostProcessorMap =
        beanFactory.getBeansOfType(BeanFactoryPostProcessor.class);
for (BeanFactoryPostProcessor beanFactoryPostProcessor : beanFactoryPostProcessorMap.values()) {
    beanFactoryPostProcessor.postProcessBeanFactory(beanFactory);
}
```

- `getBeansOfType` 会**实例化**所有 `BeanFactoryPostProcessor` 类型的 Bean，因此 BFPP 自身也走了一遍完整生命周期（此时容器里只有 `ApplicationContextAwareProcessor` 一个 BPP）。
- 回调发生在**所有 BeanDefinition 已就绪、但普通 Bean 尚未实例化**的时刻，因此它是修改 BeanDefinition 的最后窗口。

典型实现是 [`PropertyPlaceholderConfigurer`](../src/main/java/org/springframework/beans/factory/PropertyPlaceholderConfigurer.java#L28-L38)：

```java
public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
    Properties properties = loadProperties();          // 读取 properties 文件
    processProperties(beanFactory, properties);        // 替换 BeanDefinition 中的 ${...}
    StringValueResolver valueResolver = new PlaceholderResolvingStringValueResolver(properties);
    beanFactory.addEmbeddedValueResolver(valueResolver); // 供 @Value 使用
}
```

它同时完成两件事：

1. 把 XML 中 `<property value="${...}">` 的占位符替换成真实值；
2. 向容器注册 `StringValueResolver`，让后续 `@Value("${...}")` 也能解析。

> 注意：此时 `AutowiredAnnotationBeanPostProcessor` 还没注册（它在第 4 步才注册），所以 BFPP 内部的 `@Autowired` 不会生效；BFPP 应通过 `beanFactory` 主动获取依赖。

---

## 5. 阶段四：BeanPostProcessor 注册

[`registerBeanPostProcessors()`](../src/main/java/org/springframework/context/support/AbstractApplicationContext.java#L99-L104)：

```java
Map<String, BeanPostProcessor> beanPostProcessorMap = beanFactory.getBeansOfType(BeanPostProcessor.class);
for (BeanPostProcessor beanPostProcessor : beanPostProcessorMap.values()) {
    beanFactory.addBeanPostProcessor(beanPostProcessor);
}
```

这一步同样会先实例化 BPP Bean，再统一登记。典型成员：

| BPP | 触发位置 | 职责 |
| --- | --- | --- |
| `ApplicationContextAwareProcessor` | 步骤 2 手工添加 | 注入 `ApplicationContext` |
| `AutowiredAnnotationBeanPostProcessor` | 包扫描时注册定义，步骤 4 实例化 | 处理 `@Value`、`@Autowired`、`@Qualifier` |
| `DefaultAdvisorAutoProxyCreator` | XML 中显式声明，步骤 4 实例化 | 为匹配切点的 Bean 创建 AOP 代理 |

`AbstractBeanFactory#addBeanPostProcessor()` 采用“先删后加”，保证同一个实例不会重复注册：

```java
this.beanPostProcessors.remove(beanPostProcessor);
this.beanPostProcessors.add(beanPostProcessor);
```

此时 BPP 列表顺序 = `ApplicationContextAwareProcessor` → 其余 BPP（由 `getBeansOfType` 的 Map 遍历顺序决定，**不保证与 XML 声明顺序一致**）。

---

## 6. 阶段五：事件机制初始化

### 6.1 广播器

[`initApplicationEventMulticaster()`](../src/main/java/org/springframework/context/support/AbstractApplicationContext.java#L109-L113)：

```java
ConfigurableListableBeanFactory beanFactory = getBeanFactory();
applicationEventMulticaster = new SimpleApplicationEventMulticaster(beanFactory);
beanFactory.addSingleton(APPLICATION_EVENT_MULTICASTER_BEAN_NAME, applicationEventMulticaster);
```

当前实现固定创建 `SimpleApplicationEventMulticaster`，并直接 `addSingleton` 放入一级缓存（不经过完整 Bean 生命周期），没有“查找用户自定义广播器”的逻辑。

### 6.2 监听器

[`registerListeners()`](../src/main/java/org/springframework/context/support/AbstractApplicationContext.java#L118-L123)：

```java
Collection<ApplicationListener> applicationListeners = getBeansOfType(ApplicationListener.class).values();
for (ApplicationListener applicationListener : applicationListeners) {
    applicationEventMulticaster.addApplicationListener(applicationListener);
}
```

`getBeansOfType` 会实例化监听器 Bean，因此监听器也能享受依赖注入、Aware 回调等能力。

### 6.3 事件分发

[`SimpleApplicationEventMulticaster#multicastEvent()`](../src/main/java/org/springframework/context/event/SimpleApplicationEventMulticaster.java#L22-L48)：

```java
for (ApplicationListener<ApplicationEvent> applicationListener : applicationListeners) {
    if (supportsEvent(applicationListener, event)) {
        applicationListener.onApplicationEvent(event);
    }
}
```

`supportsEvent` 通过反射读取监听器实现的第一个泛型接口参数（如 `ApplicationListener<ContextRefreshedEvent>`），判断事件类型是否匹配。因此监听器需要**直接实现带具体泛型的 `ApplicationListener`**，否则解析会失败。

容器生命周期中有两个内置事件：

- `ContextRefreshedEvent`：`finishRefresh()` 发布；
- `ContextClosedEvent`：`doClose()` 发布。

---

## 7. 阶段六：finishBeanFactoryInitialization

[`finishBeanFactoryInitialization()`](../src/main/java/org/springframework/context/support/AbstractApplicationContext.java#L62-L73)：

```java
//设置类型转换器
if (beanFactory.containsBean(CONVERSION_SERVICE_BEAN_NAME)) {
    Object conversionService = beanFactory.getBean(CONVERSION_SERVICE_BEAN_NAME);
    if (conversionService instanceof ConversionService) {
        beanFactory.setConversionService((ConversionService) conversionService);
    }
}

//提前实例化单例bean
beanFactory.preInstantiateSingletons();
```

### 7.1 ConversionService 的来源

`conversionService` 通常由 [`ConversionServiceFactoryBean`](../src/main/java/org/springframework/context/support/ConversionServiceFactoryBean.java) 提供。它实现了 `FactoryBean<ConversionService>` 和 `InitializingBean`：

- `getBean("conversionService")` 返回的是 `FactoryBean#getObject()` 的结果，即 `ConversionService`；
- `afterPropertiesSet()` 在 FactoryBean 自身初始化时被调用，用来创建 `DefaultConversionService` 并注册转换器。

`AbstractBeanFactory#getBean()` 中的 `getObjectForBeanInstance()` 负责这层“解包”。

### 7.2 preInstantiateSingletons

[`DefaultListableBeanFactory#preInstantiateSingletons()`](../src/main/java/org/springframework/beans/factory/support/DefaultListableBeanFactory.java#L74-L81)：

```java
beanDefinitionMap.forEach((beanName, beanDefinition) -> {
    //只有当bean是单例且不为懒加载才会被创建
    if (beanDefinition.isSingleton() && !beanDefinition.isLazyInit()) {
        getBean(beanName);
    }
});
```

- 只处理 `singleton && !lazyInit`；
- prototype 与 `lazyInit=true` 的 Bean 在这里跳过，等到首次 `getBean()` 才创建；
- 遍历的是 `HashMap`，**创建顺序不保证**，因此不要在构造器/初始化方法中依赖其它单例的创建顺序。

---

## 8. 阶段七：finishRefresh

```java
protected void finishRefresh() {
    publishEvent(new ContextRefreshedEvent(this));
}
```

此时所有非懒加载单例已创建完成，AOP 代理也已就位，可以安全地通知监听器“容器刷新完成”。

---

## 9. Bean 实例化全流程（核心）

### 9.1 getBean：先查缓存，再创建

[`AbstractBeanFactory#getBean(String)`](../src/main/java/org/springframework/beans/factory/support/AbstractBeanFactory.java#L32-L42)：

```java
Object sharedInstance = getSingleton(name);
if (sharedInstance != null) {
    return getObjectForBeanInstance(sharedInstance, name);   // FactoryBean 解包
}

BeanDefinition beanDefinition = getBeanDefinition(name);
Object bean = createBean(name, beanDefinition);
return getObjectForBeanInstance(bean, name);
```

要点：

1. `getSingleton(name)` 会依次查一级、二级、三级缓存（见第 11 节）；
2. 命中缓存后仍需 `getObjectForBeanInstance`，因为缓存里可能是 `FactoryBean` 本身；
3. prototype 每次都会走到 `createBean`，不复用缓存。

### 9.2 createBean 与“实例化前”短路

[`AbstractAutowireCapableBeanFactory#createBean()`](../src/main/java/org/springframework/beans/factory/support/AbstractAutowireCapableBeanFactory.java#L29-L52)：

```java
Object bean = resolveBeforeInstantiation(beanName, beanDefinition);
if (bean != null) {
    return bean;
}
return doCreateBean(beanName, beanDefinition);
```

`resolveBeforeInstantiation` 会调用所有 `InstantiationAwareBeanPostProcessor#postProcessBeforeInstantiation`。如果某个处理器返回了非空对象，则**跳过常规实例化流程**，直接对它执行 `postProcessAfterInitialization` 后返回。这是 Spring 中“提前代理”的扩展点。

在当前 mini-spring 中：

- `AutowiredAnnotationBeanPostProcessor` 返回 `null`；
- `DefaultAdvisorAutoProxyCreator` 返回 `null`。

所以这条短路分支实际不会被触发，AOP 走的是“初始化后代理”的路径。但扩展点结构是完整的。

### 9.3 doCreateBean：十个步骤

[`doCreateBean()`](../src/main/java/org/springframework/beans/factory/support/AbstractAutowireCapableBeanFactory.java#L67-L108) 是 Bean 生命周期的核心：

```java
// 1. 实例化
bean = createBeanInstance(beanDefinition);

// 2. 提前暴露（三级缓存），用于解决循环依赖
if (beanDefinition.isSingleton()) {
    Object finalBean = bean;
    addSingletonFactory(beanName, () -> getEarlyBeanReference(beanName, beanDefinition, finalBean));
}

// 3. 实例化后回调，返回 false 可中断属性填充
boolean continueWithPropertyPopulation = applyBeanPostProcessorsAfterInstantiation(beanName, bean);
if (!continueWithPropertyPopulation) {
    return bean;
}

// 4. 属性填充前回调（@Value / @Autowired 在这里完成）
applyBeanPostProcessorsBeforeApplyingPropertyValues(beanName, bean, beanDefinition);

// 5. 填充 XML 属性（ref 递归 getBean、类型转换）
applyPropertyValues(beanName, bean, beanDefinition);

// 6. 初始化（Aware、初始化方法、AOP 代理）
bean = initializeBean(beanName, bean, beanDefinition);

// 7. 注册销毁回调
registerDisposableBeanIfNecessary(beanName, bean, beanDefinition);

// 8. 收敛到一级缓存
Object exposedObject = bean;
if (beanDefinition.isSingleton()) {
    //只查一级、二级缓存，不访问三级缓存
    Object earlySingletonReference = getSingleton(beanName, false);
    if (earlySingletonReference != null) {
        //二级缓存有值说明存在循环依赖，保持一级、二级缓存中的 Bean 一致
        exposedObject = earlySingletonReference;
    }
    addSingleton(beanName, exposedObject);
}
return exposedObject;
```

对应到源码行号，完整顺序如下：

| 序号 | 动作 | 代码位置 | 说明 |
| --- | --- | --- | --- |
| 1 | 实例化 | `createBeanInstance` → `InstantiationStrategy#instantiate` | 默认 `SimpleInstantiationStrategy`，走无参构造 |
| 2 | 提前暴露 | `addSingletonFactory` | 把“如何获取早期引用”放进三级缓存 |
| 3 | 实例化后回调 | `postProcessAfterInstantiation` | 返回 false 则跳过属性填充 |
| 4 | 属性填充前回调 | `postProcessPropertyValues` | 注解注入发生在这里 |
| 5 | XML 属性填充 | `applyPropertyValues` | 处理 `BeanReference` 与类型转换 |
| 6 | 初始化 | `initializeBean` | Aware → 前置 BPP → init → 后置 BPP |
| 7 | 销毁注册 | `registerDisposableBeanIfNecessary` | 仅单例 |
| 8 | 缓存收敛 | `getSingleton(beanName, false)` + `addSingleton` | 仅当存在循环依赖时，取回二级缓存中的早期引用 |

```mermaid
flowchart TD
    A["getBean(beanName)"] --> B{"一/二/三级缓存命中?"}
    B -- 是 --> C["getObjectForBeanInstance<br/>FactoryBean 解包"]
    B -- 否 --> D["createBean"]
    D --> E{"postProcessBeforeInstantiation<br/>返回非空?"}
    E -- 是 --> F["postProcessAfterInitialization"]
    F --> G["返回代理对象"]
    E -- 否 --> H["doCreateBean"]
    H --> I["1. createBeanInstance"]
    I --> J["2. addSingletonFactory<br/>写入三级缓存"]
    J --> K["3. postProcessAfterInstantiation"]
    K --> L{"返回 true?"}
    L -- 否 --> M["跳过属性填充"]
    L -- 是 --> N["4. postProcessPropertyValues<br/>@Value / @Autowired"]
    N --> O["5. applyPropertyValues<br/>ref 递归 getBean + 类型转换"]
    M --> P["6. initializeBean"]
    O --> P
    P --> P1["BeanFactoryAware.setBeanFactory"]
    P1 --> P2["postProcessBeforeInitialization<br/>ApplicationContextAware"]
    P2 --> P3["InitializingBean.afterPropertiesSet<br/>init-method"]
    P3 --> P4["postProcessAfterInitialization<br/>AOP 代理创建"]
    P4 --> Q["7. registerDisposableBeanIfNecessary"]
    Q --> R["8. getSingleton + addSingleton"]
    R --> C
    C --> S["返回 Bean"]
```

#### 有关“实例化策略”

```java
private InstantiationStrategy instantiationStrategy = new SimpleInstantiationStrategy();
```

[`SimpleInstantiationStrategy`](../src/main/java/org/springframework/beans/factory/support/SimpleInstantiationStrategy.java) 通过 `getDeclaredConstructor()` 调用无参构造。项目里还提供了 [`CglibSubclassingInstantiationStrategy`](../src/main/java/org/springframework/beans/factory/support/CglibSubclassingInstantiationStrategy.java)，但**默认未启用**，也没有构造器参数注入能力。

#### 属性填充的类型转换

[`applyPropertyValues()`](../src/main/java/org/springframework/beans/factory/support/AbstractAutowireCapableBeanFactory.java#L196-L223)：

```java
if (value instanceof BeanReference) {
    // beanA依赖beanB，先实例化beanB
    value = getBean(((BeanReference) value).getBeanName());
} else {
    Class<?> sourceType = value.getClass();
    Class<?> targetType = (Class<?>) TypeUtil.getFieldType(bean.getClass(), name);
    ConversionService conversionService = getConversionService();
    if (conversionService != null && conversionService.canConvert(sourceType, targetType)) {
        value = conversionService.convert(value, targetType);
    }
}
BeanUtil.setFieldValue(bean, name, value);
```

- `ref` 属性在这里才真正递归触发依赖 Bean 的创建；
- 字符串到数字/布尔/日期等转换依赖 `ConversionService`；
- 最终通过 Hutool 反射写字段。

### 9.4 initializeBean：Bean 初始化三段式

[`initializeBean()`](../src/main/java/org/springframework/beans/factory/support/AbstractAutowireCapableBeanFactory.java#L225-L242)：

```java
// 1. BeanFactoryAware
if (bean instanceof BeanFactoryAware) {
    ((BeanFactoryAware) bean).setBeanFactory(this);
}

// 2. 初始化前置处理
Object wrappedBean = applyBeanPostProcessorsBeforeInitialization(bean, beanName);

// 3. 初始化方法
invokeInitMethods(beanName, wrappedBean, beanDefinition);

// 4. 初始化后置处理（AOP 代理在这里产生）
wrappedBean = applyBeanPostProcessorsAfterInitialization(wrappedBean, beanName);
return wrappedBean;
```

[`invokeInitMethods()`](../src/main/java/org/springframework/beans/factory/support/AbstractAutowireCapableBeanFactory.java#L281-L293)：

```java
if (bean instanceof InitializingBean) {
    ((InitializingBean) bean).afterPropertiesSet();
}
String initMethodName = beanDefinition.getInitMethodName();
if (StrUtil.isNotEmpty(initMethodName)) {
    Method initMethod = ClassUtil.getPublicMethod(beanDefinition.getBeanClass(), initMethodName);
    initMethod.invoke(bean);
}
```

顺序是：`InitializingBean#afterPropertiesSet` → `init-method`。

#### 前置处理后置处理链的一个实现细节

```java
Object result = existingBean;
for (BeanPostProcessor processor : getBeanPostProcessors()) {
    Object current = processor.postProcessBeforeInitialization(result, beanName);
    if (current == null) {
        return result;      // 返回 null 会终止后续处理器
    }
    result = current;
}
```

`AutowiredAnnotationBeanPostProcessor` 的 `postProcessBeforeInitialization` / `postProcessAfterInitialization` 都返回 `null`，因此它一旦被遍历到，后续处理器就不会再执行。也就是说：

- `AutowiredAnnotationBeanPostProcessor` 承担的是 `postProcessPropertyValues` 阶段的注入职责；
- 如果把它和 `DefaultAdvisorAutoProxyCreator` 放在同一个容器里，**最终是否创建代理取决于 BPP 的遍历顺序**（由 Map 顺序决定）。当前测试用例没有组合使用这两种配置，这是简化实现需要注意的边界。

### 9.5 销毁回调注册

[`registerDisposableBeanIfNecessary()`](../src/main/java/org/springframework/beans/factory/support/AbstractAutowireCapableBeanFactory.java#L171-L178)：

```java
if (beanDefinition.isSingleton()) {
    if (bean instanceof DisposableBean || StrUtil.isNotEmpty(beanDefinition.getDestroyMethodName())) {
        registerDisposableBean(beanName, new DisposableBeanAdapter(bean, beanName, beanDefinition));
    }
}
```

- **只有单例**注册销毁回调；
- 需要满足“实现 `DisposableBean`”或“配置了 `destroy-method`”之一；
- [`DisposableBeanAdapter#destroy()`](../src/main/java/org/springframework/beans/factory/support/DisposableBeanAdapter.java#L30-L44) 会先调用 `DisposableBean#destroy()`，再调用自定义销毁方法，并避免同名 `destroy` 重复执行。

---

## 10. AOP 如何融入 Bean 生命周期

### 10.1 元数据准备：Pointcut 与 Advisor

AOP 的配置由 XML 中的 Bean 描述，核心是两个类：

- [`AspectJExpressionPointcut`](../src/main/java/org/springframework/aop/aspectj/AspectJExpressionPointcut.java)：用 AspectJ 解析 `execution(...)` 表达式，同时实现 `Pointcut`、`ClassFilter`、`MethodMatcher`；
- [`AspectJExpressionPointcutAdvisor`](../src/main/java/org/springframework/aop/aspectj/AspectJExpressionPointcutAdvisor.java)：把 `Pointcut` 和 `Advice` 组合成 `PointcutAdvisor`。

```xml
<bean id="pointcutAdvisor" class="org.springframework.aop.aspectj.AspectJExpressionPointcutAdvisor">
    <property name="expression" value="execution(* org.springframework.test.service.WorldService.explode(..))"/>
    <property name="advice" ref="methodInterceptor"/>
</bean>
```

注意 `advice` 引用的是 **`MethodInterceptor` 适配器**（如 `MethodBeforeAdviceInterceptor`），因为后续拦截链只接受 AOP Alliance 的 `MethodInterceptor`。

### 10.2 代理创建时机

[`DefaultAdvisorAutoProxyCreator`](../src/main/java/org/springframework/aop/framework/autoproxy/DefaultAdvisorAutoProxyCreator.java) 同时实现：

- `InstantiationAwareBeanPostProcessor`：接入 Bean 生命周期；
- `BeanFactoryAware`：拿到 `BeanFactory` 以查询所有 Advisor。

它没有使用“实例化前代理”，而是在**初始化后**介入：

```java
@Override
public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
    if (!earlyProxyReferences.contains(beanName)) {
        return wrapIfNecessary(bean, beanName);
    }
    return bean;
}
```

`earlyProxyReferences` 用于标记“该 Bean 的代理已经在循环依赖的早期暴露阶段创建过”，避免重复代理。配合：

```java
@Override
public Object getEarlyBeanReference(Object bean, String beanName) throws BeansException {
    earlyProxyReferences.add(beanName);
    return wrapIfNecessary(bean, beanName);
}
```

### 10.3 wrapIfNecessary：判断是否需要代理

```java
protected Object wrapIfNecessary(Object bean, String beanName) {
    //避免死循环
    if (isInfrastructureClass(bean.getClass())) {
        return bean;
    }

    Collection<AspectJExpressionPointcutAdvisor> advisors =
            beanFactory.getBeansOfType(AspectJExpressionPointcutAdvisor.class).values();
    ProxyFactory proxyFactory = new ProxyFactory();
    for (AspectJExpressionPointcutAdvisor advisor : advisors) {
        ClassFilter classFilter = advisor.getPointcut().getClassFilter();
        if (classFilter.matches(bean.getClass())) {
            proxyFactory.setTargetSource(new TargetSource(bean));
            proxyFactory.addAdvisor(advisor);
            proxyFactory.setMethodMatcher(advisor.getPointcut().getMethodMatcher());
        }
    }
    if (!proxyFactory.getAdvisors().isEmpty()) {
        return proxyFactory.getProxy();
    }
    return bean;
}
```

三个关键点：

1. **基础设施类跳过**：`Advice`、`Pointcut`、`Advisor` 自身不代理，否则代理 Advisor 会再次触发 Advisor 查询，形成死循环；
2. **类级别预筛选**：先用 `ClassFilter.matches` 过滤，方法级别匹配延迟到调用期；
3. **支持多个 Advisor**：所有类匹配的 Advisor 都会被加入 `ProxyFactory`，链顺序即加入顺序。

### 10.4 ProxyFactory：JDK 还是 CGLIB

[`ProxyFactory#createAopProxy()`](../src/main/java/org/springframework/aop/framework/ProxyFactory.java#L19-L25)：

```java
if (this.isProxyTargetClass() || this.getTargetSource().getTargetClass().length == 0) {
    return new CglibAopProxy(this);
}
return new JdkDynamicAopProxy(this);
```

而 [`AdvisedSupport`](../src/main/java/org/springframework/aop/AdvisedSupport.java) 中：

```java
private boolean proxyTargetClass = true;
```

也就是说 **默认走 CGLIB**；只有显式 `setProxyTargetClass(false)` 且目标类实现了接口时才走 JDK 动态代理。

| 代理方式 | 条件 | 代理对象 |
| --- | --- | --- |
| CGLIB | `proxyTargetClass=true` 或目标无接口 | 目标类的子类 |
| JDK | `proxyTargetClass=false` 且目标有接口 | 接口实现类 |

### 10.5 调用期：拦截器链如何执行

以 CGLIB 为例，[`CglibAopProxy.DynamicAdvisedInterceptor#intercept`](../src/main/java/org/springframework/aop/framework/CglibAopProxy.java#L49-L63)：

```java
Object target = advised.getTargetSource().getTarget();
Class<?> targetClass = target.getClass();
List<Object> chain = advised.getInterceptorsAndDynamicInterceptionAdvice(method, targetClass);
CglibMethodInvocation methodInvocation =
        new CglibMethodInvocation(proxy, target, method, args, targetClass, chain, methodProxy);
if (chain == null || chain.isEmpty()) {
    retVal = methodProxy.invoke(target, args);
} else {
    retVal = methodInvocation.proceed();
}
```

拦截链的构建：

[`AdvisedSupport#getInterceptorsAndDynamicInterceptionAdvice`](../src/main/java/org/springframework/aop/AdvisedSupport.java#L71-L80) → [`DefaultAdvisorChainFactory`](../src/main/java/org/springframework/aop/framework/DefaultAdvisorChainFactory.java#L21-L43)

```java
for (Advisor advisor : advisors) {
    if (advisor instanceof PointcutAdvisor) {
        PointcutAdvisor pointcutAdvisor = (PointcutAdvisor) advisor;
        if (pointcutAdvisor.getPointcut().getClassFilter().matches(actualClass)) {
            MethodMatcher mm = pointcutAdvisor.getPointcut().getMethodMatcher();
            if (mm.matches(method, actualClass)) {
                MethodInterceptor interceptor = (MethodInterceptor) advisor.getAdvice();
                interceptorList.add(interceptor);
            }
        }
    }
}
```

- 结果按 `method.hashCode()` 缓存在 `AdvisedSupport#methodCache`；
- 只处理 `PointcutAdvisor`，且 `advice` 必须能强转为 `MethodInterceptor`；
- 方法级匹配使用 `AspectJExpressionPointcut#matches(Method, Class)`，即 `matchesMethodExecution(...).alwaysMatches()`。

最终由 [`ReflectiveMethodInvocation#proceed()`](../src/main/java/org/springframework/aop/framework/ReflectiveMethodInvocation.java#L40-L52) 推进：

```java
if (this.currentInterceptorIndex == this.interceptorsAndDynamicMethodMatchers.size() - 1) {
    return method.invoke(this.target, this.arguments);
}
Object interceptor = this.interceptorsAndDynamicMethodMatchers.get(++this.currentInterceptorIndex);
return ((MethodInterceptor) interceptor).invoke(this);
```

典型的 Advice 适配器：

- [`MethodBeforeAdviceInterceptor`](../src/main/java/org/springframework/aop/framework/adapter/MethodBeforeAdviceInterceptor.java)：先 `advice.before(...)`，再 `mi.proceed()`；
- [`AfterReturningAdviceInterceptor`](../src/main/java/org/springframework/aop/framework/adapter/AfterReturningAdviceInterceptor.java)：先 `mi.proceed()`，再 `advice.afterReturning(...)`。

调用链示意（两个 Advisor）：

```
proxy.explode()
  → DynamicAdvisedInterceptor.intercept()
    → ReflectiveMethodInvocation.proceed()
      → MethodBeforeAdviceInterceptor.invoke()   [before advice]
        → proceed()
          → AfterReturningAdviceInterceptor.invoke()
            → proceed()
              → method.invoke(target)             [真实方法]
            ← 返回 retVal
          ← afterReturning(retVal)
        ← 返回
      ← 返回
```

```mermaid
sequenceDiagram
    participant Client as 调用方
    participant Proxy as AOP 代理
    participant Invocation as ReflectiveMethodInvocation
    participant Before as MethodBeforeAdviceInterceptor
    participant After as AfterReturningAdviceInterceptor
    participant Target as 目标对象

    Client->>Proxy: explode()
    Proxy->>Invocation: proceed()
    Invocation->>Before: invoke(invocation)
    Before->>Before: advice.before(...)
    Before->>Invocation: proceed()
    Invocation->>After: invoke(invocation)
    After->>Invocation: proceed()
    Invocation->>Target: method.invoke(target, args)
    Target-->>Invocation: retVal
    Invocation-->>After: retVal
    After->>After: advice.afterReturning(...)
    After-->>Invocation: retVal
    Invocation-->>Before: retVal
    Before-->>Proxy: retVal
    Proxy-->>Client: retVal
```

> 由于 `AspectJExpressionPointcut` 只注册了 `PointcutPrimitive.EXECUTION`，当前版本只支持 `execution(...)` 表达式，不支持 `within`、`@annotation` 等原语。

---

## 11. 循环依赖：三级缓存

### 11.1 三级缓存结构

[`DefaultSingletonBeanRegistry`](../src/main/java/org/springframework/beans/factory/support/DefaultSingletonBeanRegistry.java)：

| 缓存 | 字段 | 内容 |
| --- | --- | --- |
| 一级 | `singletonObjects` | 完整可用的单例 Bean（可能是代理） |
| 二级 | `earlySingletonObjects` | 早期暴露的 Bean（可能是早期代理） |
| 三级 | `singletonFactories` | `ObjectFactory`，按需生成早期引用 |

```java
@Override
public Object getSingleton(String beanName) {
    return getSingleton(beanName, true);
}

public Object getSingleton(String beanName, boolean allowEarlyReference) {
    Object singletonObject = singletonObjects.get(beanName);
    if (singletonObject == null) {
        singletonObject = earlySingletonObjects.get(beanName);
        //不是所有的getSingleton()都要去三级缓存里面查！
        if (singletonObject == null && allowEarlyReference) {
            ObjectFactory<?> singletonFactory = singletonFactories.get(beanName);
            if (singletonFactory != null) {
                singletonObject = singletonFactory.getObject();
                earlySingletonObjects.put(beanName, singletonObject);  // 三级 → 二级
                singletonFactories.remove(beanName);
            }
        }
    }
    return singletonObject;
}
```

两个重载的职责不同：

| 方法 | 调用场景 | 是否访问三级缓存 | 作用 |
| --- | --- | --- | --- |
| `getSingleton(name)` | `getBean` 查找依赖 | 是（`allowEarlyReference=true`） | 按需调用 `getEarlyBeanReference` 生成早期引用，解决循环依赖 |
| `getSingleton(name, false)` | `doCreateBean` 收尾 | 否 | 只查一级、二级缓存，取回已存在的早期引用，避免重复创建代理 |

> `allowEarlyReference` 与收尾阶段的 `earlySingletonReference` 判断来自 commit `47c228bf`、`1c2b439c`，用于修复“无循环依赖时代理对象被重复创建”的问题。

### 11.2 无代理场景

以 `A ↔ B` 为例（对应 `circular-reference-without-proxy-bean.xml`）：

1. 创建 A：实例化 → 把 A 的 `ObjectFactory` 放入三级缓存；
2. 填充 A 的 `b` 属性 → `getBean("b")`；
3. 创建 B：实例化 → 把 B 的 `ObjectFactory` 放入三级缓存；
4. 填充 B 的 `a` 属性 → `getBean("a")`；
5. `getSingleton("a", true)` 命中三级缓存 → 调用 `getEarlyBeanReference`（此时没有 AOP 处理器，返回原始 A）→ 放入二级缓存；
6. B 拿到 A 的早期引用并完成初始化 → 放入一级缓存；
7. 回到 A，填充完成 → 初始化 → 收尾时 `getSingleton("a", false)` 命中二级缓存，沿用早期引用并放入一级缓存。

由于没有代理，早期引用和最终对象是同一个实例，`b.getA() == a` 成立。

### 11.3 有代理场景

对应 `circular-reference-with-proxy-bean.xml` 与 `CircularReferenceWithProxyBeanTest`：

1. 创建 A → 三级缓存；
2. 填充 A 的 `b` → 创建 B；
3. 填充 B 的 `a` → `getSingleton("a", true)` 命中三级缓存；
4. 调用 `DefaultAdvisorAutoProxyCreator#getEarlyBeanReference`：
   - 记录 `earlyProxyReferences.add("a")`；
   - **立即创建 A 的代理对象**并返回；
5. 代理对象进入二级缓存，B 的 `a` 字段拿到的是代理；
6. B 完成 → 一级缓存；
7. 回到 A，执行 `postProcessAfterInitialization` 时发现 `earlyProxyReferences` 已包含 `"a"`，**不再重复代理**；
8. `doCreateBean` 末尾 `getSingleton("a", false)` 命中二级缓存，取回早期代理，再 `addSingleton` 放入一级缓存。

最终容器返回的 A 与 B 持有的 A 都是同一个代理对象，代理内部 `TargetSource` 指向原始 A，后续属性填充对原始 A 可见。

```mermaid
sequenceDiagram
    participant A as 创建 A
    participant Cache as 三级缓存
    participant B as 创建 B
    participant AOP as DefaultAdvisorAutoProxyCreator
    participant Ctx as 容器缓存

    A->>Cache: addSingletonFactory("a")
    A->>B: 填充属性 b → getBean("b")
    B->>Cache: addSingletonFactory("b")
    B->>Cache: getSingleton("a", true)
    Cache->>AOP: getEarlyBeanReference(a)
    AOP->>AOP: earlyProxyReferences.add("a")
    AOP-->>Cache: 返回 A 的代理
    Cache-->>B: 早期代理引用
    B-->>A: b 创建完成
    A->>AOP: postProcessAfterInitialization(a)
    AOP-->>A: 已提前代理，跳过
    A->>Ctx: getSingleton("a", false) → 代理
    A->>Ctx: addSingleton("a", 代理)
```

> 关键设计：**代理必须在“早期暴露”阶段就确定**，否则 B 会持有原始对象，而容器最终返回代理对象，两者不一致。`earlyProxyReferences` 保证初始化后置处理不会重复代理，`getSingleton(name, false)` 保证收尾阶段不会触发新的早期引用。

### 11.4 无循环依赖的代理：只创建一个代理

修复前，`doCreateBean` 收尾统一调用 `getSingleton(beanName)`（`allowEarlyReference=true`）。即使不存在循环依赖，也会命中三级缓存，通过 `getEarlyBeanReference` 再创建一次代理；这个后创建的代理最终覆盖了 `postProcessAfterInitialization` 已生成的代理，造成重复创建。

修复后，收尾调用改为 `getSingleton(beanName, false)`，只查一级、二级缓存：

| 场景 | 二级缓存 | 收尾处理 | 结果 |
| --- | --- | --- | --- |
| 无循环依赖、无代理 | 空 | 保留 `initializeBean` 返回的原始 Bean | 一个对象 |
| 无循环依赖、有代理 | 空 | 保留 `postProcessAfterInitialization` 创建的代理 | **只创建一个代理** |
| 有循环依赖、无代理 | 原始 Bean | 使用二级缓存中的早期引用 | 与 B 持有的引用相同 |
| 有循环依赖、有代理 | 早期代理 | 使用二级缓存中的早期代理 | 与 B 持有的引用相同，一级/二级缓存一致 |

四种场景对应 [`CircularReferenceWIthProxyBeanTest2`](../src/test/java/org/springframework/test/ioc/CircularReferenceWIthProxyBeanTest2.java) 的四个测试方法：

| 测试 | 场景 | 配置 |
| --- | --- | --- |
| `test1` | 无循环依赖、无代理 | `spring.xml` 中的 `helloService` |
| `test2` | 无循环依赖、有代理 | `circular-reference-with-proxy-bean-2.xml` 中的 `c` |
| `test3` | 有循环依赖、无代理 | `circular-reference-without-proxy-bean.xml` |
| `test4` | 有循环依赖、有代理 | `circular-reference-with-proxy-bean.xml` |

---

## 12. FactoryBean 的支持

[`AbstractBeanFactory#getObjectForBeanInstance()`](../src/main/java/org/springframework/beans/factory/support/AbstractBeanFactory.java#L51-L73)：

```java
if (beanInstance instanceof FactoryBean) {
    FactoryBean factoryBean = (FactoryBean) beanInstance;
    if (factoryBean.isSingleton()) {
        object = this.factoryBeanObjectCache.get(beanName);
        if (object == null) {
            object = factoryBean.getObject();
            this.factoryBeanObjectCache.put(beanName, object);
        }
    } else {
        object = factoryBean.getObject();
    }
}
```

要点：

- `getBean(name)` 返回的是 `FactoryBean#getObject()` 的结果，而不是 `FactoryBean` 本身；
- 单例 FactoryBean 的产物会缓存在 `factoryBeanObjectCache`；
- 原型 FactoryBean 每次都调用 `getObject()`；
- `ConversionServiceFactoryBean` 就是这套机制的典型应用。

---

## 13. 类型转换体系

类型转换在三个位置被使用：

1. **XML 属性填充**：`applyPropertyValues()` 中对非 `BeanReference` 的值做转换；
2. **`@Value` 注入**：`AutowiredAnnotationBeanPostProcessor` 中先 `resolveEmbeddedValue` 解析占位符，再转换；
3. **自定义转换器注册**：`ConversionServiceFactoryBean` 支持 `Converter`、`ConverterFactory`、`GenericConverter` 三种扩展。

```java
Class<?> sourceType = value.getClass();
Class<?> targetType = (Class<?>) TypeUtil.getFieldType(bean.getClass(), name);
if (conversionService != null && conversionService.canConvert(sourceType, targetType)) {
    value = conversionService.convert(value, targetType);
}
```

`ConversionService` 在 `finishBeanFactoryInitialization()` 中才被设置，但单例实例化也发生在该方法内、紧随其后，因此顺序上是安全的。

---

## 14. 完整生命周期回调顺序表

以“普通单例 + `@Value`/`@Autowired` + 初始化方法 + AOP 代理”为例，完整顺序如下：

| 顺序 | 阶段 | 回调/动作 | 说明 |
| --- | --- | --- | --- |
| 1 | 实例化前 | `InstantiationAwareBeanPostProcessor#postProcessBeforeInstantiation` | 返回非空可短路整个创建流程 |
| 2 | 实例化 | 构造器（无参） | `InstantiationStrategy` |
| 3 | 提前暴露 | `addSingletonFactory` | 写入三级缓存 |
| 4 | 实例化后 | `InstantiationAwareBeanPostProcessor#postProcessAfterInstantiation` | 返回 false 跳过属性填充 |
| 5 | 属性填充前 | `InstantiationAwareBeanPostProcessor#postProcessPropertyValues` | `@Value`、`@Autowired`/`@Qualifier` |
| 6 | 属性填充 | `applyPropertyValues` | `ref` 递归 `getBean`，类型转换 |
| 7 | Aware | `BeanFactoryAware#setBeanFactory` | 在 `initializeBean` 开头 |
| 8 | 初始化前 | `BeanPostProcessor#postProcessBeforeInitialization` | `ApplicationContextAwareProcessor` 注入容器 |
| 9 | 初始化 | `InitializingBean#afterPropertiesSet` | |
| 10 | 初始化 | `init-method` | XML 配置的方法 |
| 11 | 初始化后 | `BeanPostProcessor#postProcessAfterInitialization` | **AOP 代理创建** |
| 12 | 销毁注册 | `registerDisposableBeanIfNecessary` | 仅单例 |
| 13 | 缓存收敛 | `addSingleton` | 写入一级缓存 |
| 14 | 容器关闭 | `DisposableBean#destroy` / `destroy-method` | 仅单例 |

> 注意：第 7 步 `BeanFactoryAware` 早于第 8 步的 BPP 前置处理；`ApplicationContextAware` 则是在 BPP 前置处理中完成的。

### 14.1 示例：@Component + @Value + @Autowired + 初始化方法 + AOP 代理

本示例通过 `component-scan` 扫描 `@Component` 注册 Bean，对应的测试方法、配置和 Bean 分别是：

- 测试：[`AutoProxyTest#testBeanLifecycleWithAnnotationAndAop()`](../src/test/java/org/springframework/test/aop/AutoProxyTest.java)
- 配置：[`bean-lifecycle-with-annotation-and-aop.xml`](../src/test/resources/bean-lifecycle-with-annotation-and-aop.xml)
- Bean：[`AnnotatedProxyBean`](../src/test/java/org/springframework/test/bean/AnnotatedProxyBean.java)

**该示例的实际回调顺序：**

| 顺序 | 动作 | 说明 |
| --- | --- | --- |
| 1 | `refreshBeanFactory()` | 扫描到 `annotatedProxyBean`、`car`、`person`，并注册 `AutowiredAnnotationBeanPostProcessor` 定义 |
| 2 | `PropertyPlaceholderConfigurer` | 将 `${brand}` 替换为 `lamborghini`，并注册 `@Value` 使用的 `StringValueResolver` |
| 3 | 注册 BPP | `ApplicationContextAwareProcessor`、`DefaultAdvisorAutoProxyCreator`、`AutowiredAnnotationBeanPostProcessor` |
| 4 | `preInstantiateSingletons()` | 触发 `getBean("annotatedProxyBean")` |
| 5 | 实例化 | 无参构造创建原始对象 |
| 6 | 提前暴露 | 原始对象的 `ObjectFactory` 进入三级缓存 |
| 7 | `postProcessAfterInstantiation` | 默认返回 true，继续属性填充 |
| 8 | `postProcessPropertyValues` | `@Value` 注入 `brand=lamborghini`；`@Autowired` 触发 `getBean(Car.class)` 创建并注入 `car` |
| 9 | `applyPropertyValues` | 本示例没有 XML 属性，直接进入初始化 |
| 10 | `postProcessBeforeInitialization` | `ApplicationContextAwareProcessor` 未命中；`DefaultAdvisorAutoProxyCreator` 无操作；`AutowiredAnnotationBeanPostProcessor` 返回 null 终止前置链 |
| 11 | `afterPropertiesSet` | `initialized=true` |
| 12 | `postProcessAfterInitialization` | `DefaultAdvisorAutoProxyCreator` 命中切点，通过 `ProxyFactory` 创建 CGLIB 代理 |
| 13 | 缓存收敛 | `getSingleton("annotatedProxyBean", false)` 只查一级、二级缓存；无循环依赖时二级缓存为空，保留步骤 12 的代理并写入一级缓存 |
| 14 | `finishRefresh()` | 发布 `ContextRefreshedEvent`，容器启动完成 |
| 15 | 调用 `work()` | 拦截链先执行 `RecordingBeforeAdvice#before`，再执行目标方法 |

> 说明：本示例不存在循环依赖，收尾阶段不会访问三级缓存，因此不会重复创建代理；容器最终返回的就是步骤 12 中 `postProcessAfterInitialization` 创建的代理。

---

## 15. 容器关闭

[`AbstractApplicationContext#doClose()`](../src/main/java/org/springframework/context/support/AbstractApplicationContext.java#L181-L187)：

```java
protected void doClose() {
    //发布容器关闭事件
    publishEvent(new ContextClosedEvent(this));
    //执行单例bean的销毁方法
    destroyBeans();
}
```

`destroyBeans()` → `DefaultSingletonBeanRegistry#destroySingletons()`：

```java
ArrayList<String> beanNames = new ArrayList<>(disposableBeans.keySet());
for (String beanName : beanNames) {
    DisposableBean disposableBean = disposableBeans.remove(beanName);
    disposableBean.destroy();
}
```

触发方式：

- `applicationContext.close()`；
- `applicationContext.registerShutdownHook()`：注册 JVM 关闭钩子，在进程退出前调用 `doClose()`。

销毁顺序同样是 `HashMap` 遍历顺序，不保证与创建顺序相反。

---

## 16. 与真实 Spring 的主要差异

| 维度 | mini-spring | 真实 Spring |
| --- | --- | --- |
| 环境准备 | 无 `prepareRefresh`、无 `Environment` | 有环境变量、Profile、属性源 |
| 配置方式 | XML + `@Component` 扫描 | XML、注解、Java Config、Groovy 等 |
| 构造器注入 | 不支持，仅无参构造 + 字段注入 | 完整支持 |
| `@Autowired` | 仅字段注入、按类型/`@Qualifier` 按名 | 构造器/方法/字段、`@Primary`、`ObjectProvider` 等 |
| BFPP 排序 | 不排序、不递归处理 | `PriorityOrdered`/`Ordered`、分组多轮执行 |
| BPP 顺序 | `Map` 遍历，顺序不保证 | 明确排序规则 |
| AOP 切点 | 仅 `execution` | 完整 AspectJ 原语、`@Aspect` 注解 |
| 代理选择 | 默认 CGLIB | 默认 JDK（有接口时），可配置 |
| 循环依赖 | 三级缓存 + 早期代理 | 三级缓存 + 更复杂的 `SmartInstantiationAwareBeanPostProcessor` |
| 线程安全 | `HashMap`，非线程安全 | `ConcurrentHashMap`、锁与并发控制 |
| 事件机制 | 同步、单广播器 | 支持异步、`ApplicationEventPublisher` 扩展 |
| 销毁顺序 | `HashMap` 遍历 | 依赖关系感知的销毁顺序 |

---

## 17. 测试用例索引（按学习路径）

### IoC 基础

| 主题 | 测试类 | 配置 |
| --- | --- | --- |
| XML 定义 Bean | `XmlFileDefineBeanTest` | `spring.xml` |
| 属性填充/引用注入 | `PopulateBeanWithPropertyValuesTest` | `populate-proxy-bean-with-property-values.xml` |
| 应用上下文 | `ApplicationContextTest` | `spring.xml` |
| BFPP / BPP | `BeanFactoryPostProcessorAndBeanPostProcessorTest` | `spring.xml` |
| 初始化与销毁 | `InitAndDestoryMethodTest` | `init-and-destroy-method.xml` |
| Aware 接口 | `AwareInterfaceTest` | `spring.xml` |
| prototype 作用域 | `PrototypeBeanTest` | `prototype-bean.xml` |
| FactoryBean | `FactoryBeanTest` | `factory-bean.xml` |
| 事件监听 | `EventAndEventListenerTest` | `event-and-event-listener.xml` |
| 包扫描 | `PackageScanTest` | `package-scan.xml` |
| `@Value` | `ValueAnnotationTest` | `value-annotation.xml` |
| `@Autowired` | `AutowiredAnnotationTest` | `autowired-annotation.xml` |
| 占位符 | `PropertyPlaceholderConfigurerTest` | `property-placeholder-configurer.xml` |
| 类型转换 | `TypeConversionFirstPartTest` / `TypeConversionSecondPartTest` | `type-conversion-second-part.xml` |
| 懒加载 | `LazyInitTest` | `lazy-test.xml` |

### AOP

| 主题 | 测试类 |
| --- | --- |
| 切点表达式解析 | `PointcutExpressionTest` |
| JDK 动态代理 | `DynamicProxyTest` |
| ProxyFactory | `ProxyFactoryTest` |
| 自动代理 | `AutoProxyTest`（`auto-proxy.xml`） |

### 循环依赖

| 主题 | 测试类 | 配置 |
| --- | --- | --- |
| 无代理 | `CircularReferenceWithoutProxyBeanTest` | `circular-reference-without-proxy-bean.xml` |
| 有代理 | `CircularReferenceWithProxyBeanTest` | `circular-reference-with-proxy-bean.xml` |

---

## 18. 关键类清单

| 层次 | 类 | 职责 |
| --- | --- | --- |
| 上下文 | `AbstractApplicationContext` | `refresh()` 总编排、事件发布、关闭 |
| 上下文 | `AbstractRefreshableApplicationContext` | 创建 BeanFactory、加载定义 |
| 上下文 | `AbstractXmlApplicationContext` | XML 配置入口 |
| 上下文 | `ClassPathXmlApplicationContext` | 构造即启动 |
| 定义读取 | `XmlBeanDefinitionReader` | 解析 XML、`component-scan` |
| 定义读取 | `ClassPathBeanDefinitionScanner` | 扫描 `@Component`、注册注解处理器 |
| BeanFactory | `DefaultListableBeanFactory` | BeanDefinition 注册表、按类型查询 |
| BeanFactory | `AbstractBeanFactory` | `getBean`、FactoryBean 解包、BPP 列表 |
| BeanFactory | `AbstractAutowireCapableBeanFactory` | 实例化、属性填充、初始化、销毁注册 |
| BeanFactory | `DefaultSingletonBeanRegistry` | 三级缓存、单例注册、销毁集合 |
| 扩展点 | `BeanFactoryPostProcessor` | 修改 BeanDefinition |
| 扩展点 | `BeanPostProcessor` | Bean 初始化前后增强 |
| 扩展点 | `InstantiationAwareBeanPostProcessor` | 实例化前后、属性填充前增强、早期引用 |
| 注解 | `AutowiredAnnotationBeanPostProcessor` | `@Value`、`@Autowired`、`@Qualifier` |
| 类型转换 | `ConversionService` / `ConversionServiceFactoryBean` | 属性与注解值类型转换 |
| 事件 | `SimpleApplicationEventMulticaster` | 同步事件广播 |
| AOP | `AspectJExpressionPointcut` | `execution` 表达式匹配 |
| AOP | `AspectJExpressionPointcutAdvisor` | Pointcut + Advice |
| AOP | `DefaultAdvisorAutoProxyCreator` | 自动代理创建 |
| AOP | `ProxyFactory` / `AdvisedSupport` | 代理工厂与拦截链缓存 |
| AOP | `JdkDynamicAopProxy` / `CglibAopProxy` | 两种代理实现 |
| AOP | `ReflectiveMethodInvocation` | 拦截器链推进 |
| 生命周期 | `DisposableBeanAdapter` | 统一销毁回调 |

---

## 19. 一句话总结

mini-spring 的 Bean 生命周期可以压缩成：

> **`refresh()` 先搭好容器与扩展点，再由 `preInstantiateSingletons()` 驱动每个单例走“实例化 → 提前暴露 → 属性填充（XML/注解）→ Aware → 初始化 → BPP 后置处理（AOP 代理）→ 缓存收敛”的流水线，最后通过事件与销毁回调闭合整个生命周期。**

AOP 不是额外的一条链路，而是 `BeanPostProcessor` 在生命周期末尾的一次“对象替换”；循环依赖依赖三级缓存与早期代理引用来保证引用一致性。
