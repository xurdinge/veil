# SnakeYAML bundles an optional JavaBeans serializer. BT only stores maps and
# primitive values, never JavaBeans. These desktop classes do not exist on Android.
-dontwarn java.beans.BeanInfo
-dontwarn java.beans.IntrospectionException
-dontwarn java.beans.Introspector
-dontwarn java.beans.PropertyDescriptor
