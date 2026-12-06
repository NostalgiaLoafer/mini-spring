package org.springframework.test.bean;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 普通单例：@Value + @Autowired + 初始化方法 + AOP 代理
 *
 * @author derekyi
 */
@Component
public class AnnotatedProxyBean implements InitializingBean {

	@Value("${brand}")
	private String brand;

	@Autowired
	private Car car;

	private String name = "mini-spring";

	private boolean initialized;

	/**
	 * 初始化方法
	 */
	@Override
	public void afterPropertiesSet() throws Exception {
		this.initialized = true;
	}

	/**
	 * 被 AOP 切点匹配的方法
	 */
	public String work() {
		System.out.println("work...");
		return name + ":" + brand;
	}

	public String getBrand() {
		return brand;
	}

	public Car getCar() {
		return car;
	}

	public String getName() {
		return name;
	}

	public boolean isInitialized() {
		return initialized;
	}
}
