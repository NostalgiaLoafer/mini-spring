package org.springframework.test.bean;

/**
 * @author derekyi
 * @date 2021/1/25
 */
public class A {

	private B b;

	private String brand;

	public void func(){}

	public B getB() {
		return b;
	}

	public void setB(B b) {
		this.b = b;
	}

	public String getBrand() {
		return brand;
	}

	public void setBrand(String brand) {
		this.brand = brand;
	}
}
