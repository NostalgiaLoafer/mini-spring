package org.springframework.test.aop;

import org.junit.Test;
import org.springframework.context.support.ClassPathXmlApplicationContext;
import org.springframework.test.bean.AnnotatedProxyBean;
import org.springframework.test.service.WorldService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * @author derekyi
 * @date 2020/12/6
 */
public class AutoProxyTest {

	@Test
	public void testAutoProxy() throws Exception {
		ClassPathXmlApplicationContext applicationContext = new ClassPathXmlApplicationContext("classpath:auto-proxy.xml");

		//获取代理对象
		WorldService worldService = applicationContext.getBean("worldService", WorldService.class);
		worldService.explode();
	}

	@Test
	public void testPopulateProxyBeanWithPropertyValues() throws Exception {
		ClassPathXmlApplicationContext applicationContext = new ClassPathXmlApplicationContext("classpath:populate-proxy-bean-with-property-values.xml");

		//获取代理对象
		WorldService worldService = applicationContext.getBean("worldService", WorldService.class);
		worldService.explode();
		assertThat(worldService.getName()).isEqualTo("earth");
	}

	/**
	 * 普通单例 + @Value + @Autowired + 初始化方法 + AOP 代理的完整生命周期
	 */
	@Test
	public void testBeanLifecycleWithAnnotationAndAop() throws Exception {
		ClassPathXmlApplicationContext applicationContext =
				new ClassPathXmlApplicationContext("classpath:bean-lifecycle-with-annotation-and-aop.xml");

		AnnotatedProxyBean bean = applicationContext.getBean("annotatedProxyBean", AnnotatedProxyBean.class);
		String work = bean.work();
		System.out.println(work);

//		//初始化方法（InitializingBean#afterPropertiesSet）已执行
//		assertThat(bean.isInitialized()).isTrue();
//		//普通字段
//		assertThat(bean.getName()).isEqualTo("mini-spring");
//		//@Value 注入
//		assertThat(bean.getBrand()).isEqualTo("lamborghini");
//		//@Autowired 注入
//		assertThat(bean.getCar()).isNotNull();
//		assertThat(bean.getCar().getBrand()).isEqualTo("lamborghini");
//		//AOP 代理生效：容器返回的是 CGLIB 生成的子类
//		assertThat(bean.getClass()).isNotEqualTo(AnnotatedProxyBean.class);
//		//被切点匹配的方法可以正常执行
//		assertThat(bean.work()).isEqualTo("mini-spring:lamborghini");
//
//		//前置增强只对 work 方法生效
//		RecordingBeforeAdvice advice = applicationContext.getBean("recordingAdvice", RecordingBeforeAdvice.class);
//		assertThat(advice.getInvokedMethods()).containsExactly("work");
	}
}
